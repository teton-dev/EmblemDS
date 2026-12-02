#!/usr/bin/env python3
"""Makes the game picker's 3DS cartridge (CartStage.java) from the "3DS Cartridge" model by SGLilac
(CC BY 4.0, https://sketchfab.com/3d-models/3ds-cartridge-e075af04a56f4d31bbd7d92365f1d8fc; the credit is in
assets/licenses/3DS-CARTRIDGE-MODEL.txt and THIRD_PARTY_NOTICES.md).

    python cart3ds.py 3ds_cartridge.zip android/exalt/assets/cart

Writes, into the output folder:
  cart3ds.mesh  the triangles, centred, 1 unit tall, label facing +Z, contacts down
  body.png      the model's colour texture at 1024x1024, with the sample label it came with (another
                publisher's game, with trademarks) painted over as a blank sticker, and the code
                stamped on the back painted over as plain plastic: the app draws the game's own label
                and code there

Mesh file (little endian): "CRT3", u32 vertex count, u32 index count, then the texture's label
rectangle and back-code rectangle (4 f32 each: u0 v0 u1 v1, v down), then per vertex 8 f32 (position
xyz, normal xyz, texture uv), then u16 indices.

Needs Pillow (only for the texture). Run it again only when the model or this file changes: its
outputs are checked in.
"""
import io
import json
import math
import os
import struct
import sys
import zipfile

from PIL import Image, ImageDraw

# The sample sticker and stamp in the model's 2048x2048 colour texture (measured; see the commit that added this)
STICKER = (1125, 86, 1931, 948)
# its bottom-left corner is cut off: from (left, NOTCH_Y) to (NOTCH_X, bottom)
NOTCH_Y, NOTCH_X = 893, 1185
STAMP = (190, 530, 780, 630)
STICKER_COLOR = (240, 240, 236)
TEXTURE_SIZE = 1024


def accessor(doc, blob, index):
    kinds = {5126: "f", 5123: "H", 5125: "I"}
    widths = {"SCALAR": 1, "VEC2": 2, "VEC3": 3, "VEC4": 4}
    acc = doc["accessors"][index]
    view = doc["bufferViews"][acc["bufferView"]]
    fmt = "<" + kinds[acc["componentType"]] * widths[acc["type"]]
    stride = view.get("byteStride") or struct.calcsize(fmt)
    start = view.get("byteOffset", 0) + acc.get("byteOffset", 0)
    return [struct.unpack_from(fmt, blob, start + i * stride) for i in range(acc["count"])]


def matrix(node):
    m = node.get("matrix")
    if m is None:
        return [[1.0 if r == c else 0.0 for c in range(4)] for r in range(4)]
    return [[m[c * 4 + r] for c in range(4)] for r in range(4)]  # glTF is column-major


def multiply(a, b):
    return [[sum(a[r][k] * b[k][c] for k in range(4)) for c in range(4)] for r in range(4)]


def mesh(doc, blob):
    """The model's one textured primitive, in the model's world space."""
    world = None

    def visit(index, parent):
        nonlocal world
        node = doc["nodes"][index]
        here = multiply(parent, matrix(node))
        if "mesh" in node:
            world = here
        for child in node.get("children", []):
            visit(child, here)

    identity = matrix({})
    for root in doc["scenes"][doc.get("scene", 0)]["nodes"]:
        visit(root, identity)
    primitive = doc["meshes"][0]["primitives"][0]
    positions = accessor(doc, blob, primitive["attributes"]["POSITION"])
    normals = accessor(doc, blob, primitive["attributes"]["NORMAL"])
    uvs = accessor(doc, blob, primitive["attributes"]["TEXCOORD_0"])
    indices = [i[0] for i in accessor(doc, blob, primitive["indices"])]
    point = lambda p: tuple(sum(world[r][k] * p[k] for k in range(3)) + world[r][3] for r in range(3))

    def direction(n):
        v = [sum(world[r][k] * n[k] for k in range(3)) for r in range(3)]
        size = math.sqrt(sum(c * c for c in v)) or 1.0
        return tuple(c / size for c in v)

    return [point(p) for p in positions], [direction(n) for n in normals], uvs, indices


def convert(zip_path, out_dir):
    with zipfile.ZipFile(zip_path) as z:
        doc = json.loads(z.read("scene.gltf"))
        blob = z.read("scene.bin")
        texture = Image.open(io.BytesIO(z.read(doc["images"][0]["uri"]))).convert("RGB")
        license_text = z.read("license.txt").decode("utf-8")
    positions, normals, uvs, indices = mesh(doc, blob)

    # Lying flat in the model: the label faces +Y and the sticker's top is at -Z. Turned so that the label faces
    # +Z and the top is up: x stays, y = -z, z = y (a rotation, no mirror image).
    turn = lambda v: (v[0], -v[2], v[1])
    positions = [turn(p) for p in positions]
    normals = [turn(n) for n in normals]
    lo = [min(p[i] for p in positions) for i in range(3)]
    hi = [max(p[i] for p in positions) for i in range(3)]
    centre = [(lo[i] + hi[i]) / 2 for i in range(3)]
    scale = 1.0 / (hi[1] - lo[1])
    positions = [tuple((p[i] - centre[i]) * scale for i in range(3)) for p in positions]

    size = texture.width
    label = tuple(v / size for v in STICKER)
    stamp = tuple(v / size for v in STAMP)
    os.makedirs(out_dir, exist_ok=True)
    with open(os.path.join(out_dir, "cart3ds.mesh"), "wb") as f:
        f.write(struct.pack("<4sII", b"CRT3", len(positions), len(indices)))
        f.write(struct.pack("<8f", *label, *stamp))
        for p, n, uv in zip(positions, normals, uvs):
            f.write(struct.pack("<8f", *p, *n, *uv))
        f.write(struct.pack(f"<{len(indices)}H", *indices))

    # The body: the sample sticker becomes a blank one of the same shape, the stamp plain plastic (the plastic
    # just under it, which has the same grain)
    draw = ImageDraw.Draw(texture)
    left, top, right, bottom = STICKER
    draw.polygon([(left, top), (right, top), (right, bottom), (NOTCH_X, bottom), (left, NOTCH_Y)], fill=STICKER_COLOR)
    x0, y0, x1, y1 = STAMP
    patch = texture.crop((x0, y1 + 20, x1, y1 + 20 + (y1 - y0)))
    texture.paste(patch, (x0, y0))
    texture.resize((TEXTURE_SIZE, TEXTURE_SIZE), Image.LANCZOS).save(os.path.join(out_dir, "body.png"), optimize=True)

    licenses = os.path.join(os.path.dirname(os.path.abspath(out_dir)), "licenses")
    os.makedirs(licenses, exist_ok=True)
    with open(os.path.join(licenses, "3DS-CARTRIDGE-MODEL.txt"), "w", encoding="utf-8", newline="\n") as f:
        f.write(license_text.strip() + "\n\nChanged for EmblemDS: the sample label and the code on the back are painted"
                " over; the game picker draws each game's own label (its icon and banner, read from the player's"
                " copy) and code there.\n")
    print(f"{out_dir}: {len(positions)} vertices, {len(indices) // 3} triangles, size "
          f"{[round((hi[i] - lo[i]) * scale, 3) for i in range(3)]}, label {[round(v, 4) for v in label]}")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    convert(sys.argv[1], sys.argv[2])
