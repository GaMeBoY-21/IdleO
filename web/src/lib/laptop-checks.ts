/** The laptop's own checks, by the names its app sends, in the owner's words. The app's window says what to do about each. */
const TITLES: Record<string, string> = {
  distro_registered: "IdleO's Linux space",
  lockdown_config: "the Linux space's settings",
  gpu_visible: "the GPU in the Linux space",
  container_runtime: "the job engine",
  runner: "the job runner",
  scratch_encryption: "encryption for jobs' files",
  kernel_current: "Windows' Linux kernel",
  gpu_in_container: "a job's use of the GPU",
  lockdown: "the sandbox",
  network_lockdown: "the network rules",
  gpu_scrub: "wiping the GPU's memory",
  windows_current: "Windows security updates",
  gpu_driver_current: "the NVIDIA driver",
  clock: "the laptop's clock",
  disk: "free disk space",
  storage_speed: "the connection to storage",
};

export const checkTitle = (name: string) => TITLES[name] ?? "one of its checks";

export const checkTitles = (names: string[]) => [...new Set(names.map(checkTitle))].join(", ");
