. "$(dirname "$0")/env.sh"; cmake -G Ninja -S $E -B $E/b/engine $TC -DNOISE_LIB=$P/lib/liblibnoise_static.a "$@"
