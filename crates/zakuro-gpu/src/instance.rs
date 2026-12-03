//! the system's Vulkan library and an instance of it, on any host, macOS's
//! included, where Vulkan is MoltenVK over Metal and only shows up to an
//! instance that asks for portable drivers.

use ash::vk;
use std::ffi::{c_char, CStr};

/// where macOS keeps a Vulkan library when the loader's own name finds
/// none: Homebrew's on Apple silicon and on Intel, then MoltenVK by itself,
/// which a program can start straight from without the loader.
#[cfg(target_os = "macos")]
const MACOS_LIBRARIES: [&str; 4] = [
    "/opt/homebrew/lib/libvulkan.1.dylib",
    "/usr/local/lib/libvulkan.1.dylib",
    "/opt/homebrew/lib/libMoltenVK.dylib",
    "/usr/local/lib/libMoltenVK.dylib",
];

/// the MoltenVK Zakuro.app comes with, in its Frameworks folder, which asks
/// nothing of the computer.
#[cfg(target_os = "macos")]
fn bundled() -> Option<std::path::PathBuf> {
    let program = std::env::current_exe().ok()?;
    Some(program.parent()?.parent()?.join("Frameworks/libMoltenVK.dylib"))
}

/// the system's Vulkan library, by the loader's name, or on macOS the one
/// Zakuro.app comes with first, and after it from where Homebrew and the
/// Vulkan SDK put it. the error is the one for the loader's name, which says
/// where it looked.
pub(crate) fn entry() -> Result<ash::Entry, ash::LoadingError> {
    // ZAKURO_VULKAN_LIBRARY=path loads that library in the loader's place, a driver such as
    // Mesa's Turnip on its own, for the harness to compare drivers (the Android app loads one
    // through adrenotools, crates/zakuro-android/src/driver.rs)
    if let Some(path) = std::env::var_os("ZAKURO_VULKAN_LIBRARY") {
        // Android drivers built as a HAL module (Turnip's packages) export only HMI
        #[cfg(target_os = "android")]
        if let Some(entry) = hal::entry(&path) {
            return Ok(entry);
        }
        // SAFETY: a Vulkan library the user named, which exports vkGetInstanceProcAddr
        return unsafe { ash::Entry::load_from(path) };
    }
    #[cfg(target_os = "macos")]
    if let Some(path) = bundled().filter(|path| path.is_file()) {
        // SAFETY: a Vulkan library at a path of its own
        if let Ok(entry) = unsafe { ash::Entry::load_from(path) } {
            return Ok(entry);
        }
    }
    // SAFETY: loads the system's Vulkan library, which is the documented way
    // to start
    let error = match unsafe { ash::Entry::load() } {
        Ok(entry) => return Ok(entry),
        Err(error) => error,
    };
    #[cfg(target_os = "macos")]
    for path in MACOS_LIBRARIES {
        // SAFETY: as above, a Vulkan library at a path of its own
        if let Ok(entry) = unsafe { ash::Entry::load_from(path) } {
            return Ok(entry);
        }
    }
    Err(error)
}

/// an instance with the extensions given, and the drivers that implement
/// Vulkan on top of another API, MoltenVK's, when the library lists them
/// apart, as the loader does from 1.3.216 on.
pub(crate) fn new(entry: &ash::Entry, application: &vk::ApplicationInfo, extensions: &[*const c_char]) -> ash::prelude::VkResult<ash::Instance> {
    // SAFETY: a query of the library, with no layer named
    let available = unsafe { entry.enumerate_instance_extension_properties(None) }.unwrap_or_default();
    let portable = available.iter().any(|e| e.extension_name_as_c_str() == Ok(ash::khr::portability_enumeration::NAME));
    let mut extensions = extensions.to_vec();
    let mut flags = vk::InstanceCreateFlags::empty();
    if portable {
        extensions.push(ash::khr::portability_enumeration::NAME.as_ptr());
        flags |= vk::InstanceCreateFlags::ENUMERATE_PORTABILITY_KHR;
    }
    let info = vk::InstanceCreateInfo::default().application_info(application).enabled_extension_names(&extensions).flags(flags);
    // SAFETY: extensions the library lists, the caller's included
    unsafe { entry.create_instance(&info, None) }
}

/// the extension a device made on a GPU has to be made with when the GPU
/// does only part of Vulkan, as MoltenVK's do, none on any other.
pub(crate) fn portability_subset(instance: &ash::Instance, physical: vk::PhysicalDevice) -> Option<&'static CStr> {
    // SAFETY: a query on a GPU of the instance
    let available = unsafe { instance.enumerate_device_extension_properties(physical) }.unwrap_or_default();
    available
        .iter()
        .any(|e| e.extension_name_as_c_str() == Ok(ash::khr::portability_subset::NAME))
        .then_some(ash::khr::portability_subset::NAME)
}

/// an Android Vulkan HAL module opened the way the platform's loader opens it, for
/// ZAKURO_VULKAN_LIBRARY: the module's "vk0" device gives vkGetInstanceProcAddr.
#[cfg(target_os = "android")]
mod hal {
    use ash::vk;
    use std::ffi::{c_char, c_int, c_void};

    extern "C" {
        fn dlopen(name: *const c_char, flags: c_int) -> *mut c_void;
        fn dlsym(library: *mut c_void, name: *const c_char) -> *mut c_void;
    }

    /// hardware/libhardware's hw_module_t, as far as its methods.
    #[repr(C)]
    struct Module {
        tag: u32,
        module_api_version: u16,
        hal_api_version: u16,
        id: *const c_char,
        name: *const c_char,
        author: *const c_char,
        methods: *const Methods,
    }

    #[repr(C)]
    struct Methods {
        open: unsafe extern "C" fn(*const Module, *const c_char, *mut *mut Device) -> c_int,
    }

    /// hwvulkan_device_t: hw_device_t, then the three functions.
    #[repr(C)]
    struct Device {
        tag: u32,
        version: u32,
        module: *const Module,
        reserved: [u64; 12],
        close: *const c_void,
        enumerate_instance_extension_properties: *const c_void,
        create_instance: *const c_void,
        get_instance_proc_addr: vk::PFN_vkGetInstanceProcAddr,
    }

    /// the module's entry, none where the library is not a HAL module or does not open.
    /// the library stays loaded for the process.
    pub(super) fn entry(path: &std::ffi::OsStr) -> Option<ash::Entry> {
        let path = std::ffi::CString::new(path.as_encoded_bytes()).ok()?;
        // SAFETY: the library and its HMI are laid out as libhardware's headers say; it is
        // never unloaded, so the functions taken from it stay valid
        unsafe {
            let library = dlopen(path.as_ptr(), 2);
            if library.is_null() {
                return None;
            }
            let module = dlsym(library, c"HMI".as_ptr()) as *const Module;
            if module.is_null() || (*module).methods.is_null() {
                return None;
            }
            let mut device: *mut Device = std::ptr::null_mut();
            if ((*(*module).methods).open)(module, c"vk0".as_ptr(), &mut device) != 0 || device.is_null() {
                log::warn!("the Vulkan HAL module {} did not open", path.to_string_lossy());
                return None;
            }
            log::info!("Vulkan from the HAL module {}", path.to_string_lossy());
            Some(ash::Entry::from_static_fn(ash::StaticFn { get_instance_proc_addr: (*device).get_instance_proc_addr }))
        }
    }
}
