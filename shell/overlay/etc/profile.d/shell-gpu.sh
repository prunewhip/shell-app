# The phone's GPU, on from the start: Turnip (Vulkan), and OpenGL through it (Zink) once `pkg install mesa` is there.
export VK_DRIVER_FILES=/data/data/home.shell/files/usr/share/vulkan/icd.d/freedreno_icd.aarch64.json
export MESA_LOADER_DRIVER_OVERRIDE=zink GALLIUM_DRIVER=zink
