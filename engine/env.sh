export E=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd) NDK=${NDK:-$HOME/Android/Sdk/ndk/29.0.14206865} API=31
export T=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin P=$E/out SRC=$E/src
export TC="-DCMAKE_TOOLCHAIN_FILE=$NDK/build/cmake/android.toolchain.cmake -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-31 -DANDROID_STL=c++_static -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON -DCMAKE_POLICY_VERSION_MINIMUM=3.5 -DCMAKE_INSTALL_PREFIX=$P -DCMAKE_FIND_ROOT_PATH=$P -DBUILD_SHARED_LIBS=OFF"
