if(NOT TARGET bytehook::bytehook)
add_library(bytehook::bytehook SHARED IMPORTED)
set_target_properties(bytehook::bytehook PROPERTIES
    IMPORTED_LOCATION "/root/.gradle/caches/9.5.0/transforms/00123637aa81da2d3197aa9468a3f591/transformed/bytehook-1.0.10/prefab/modules/bytehook/libs/android.arm64-v8a/libbytehook.so"
    INTERFACE_INCLUDE_DIRECTORIES "/root/.gradle/caches/9.5.0/transforms/00123637aa81da2d3197aa9468a3f591/transformed/bytehook-1.0.10/prefab/modules/bytehook/include"
    INTERFACE_LINK_LIBRARIES ""
)
endif()

