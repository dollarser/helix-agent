# Common inputs and compilation for isolated desktop and Android experiments.
# Callers set work and probe_dir and create work/archive and work/src.
fetch() {
    local url=$1 target=$2 checksum=$3
    curl --fail --silent --show-error --location "$url" -o "$target"
    printf '%s  %s\n' "$checksum" "$target" | shasum -a 256 -c -
}
fetch_native() {
    local revision=48bbe69e9a9841ab206eb2dc13f9e566890f367b
    fetch "https://codeload.github.com/cashapp/zipline/tar.gz/$revision" "$work/archive/source.tgz" 2f79006696f3615342139e51f752bd9b66e5135ae0d76e501d86322b181fb689
    tar -xzf "$work/archive/source.tgz" -C "$work/src" "zipline-$revision/zipline/native"
    native="$work/src/zipline-$revision/zipline/native"
}
compile_native() {
    local cc=$1 cxx=$2 obj=$3 output=$4
    shift 4
    local version src
    version=$(<"$native/quickjs/VERSION")
    local flags=(-fPIC -O1 -fstrict-aliasing "-DCONFIG_VERSION=\"$version\"" -I"$native" "${jni_includes[@]}")
    for src in "$native"/quickjs/*.c "$native"/common/*.c; do
        "$cc" "${flags[@]}" -std=gnu11 -c "$src" -o "$obj/$(basename "$src").o"
    done
    for src in "$native"/*.cpp "$probe_dir/PendingJob.cpp"; do
        "$cxx" "${flags[@]}" -std=c++17 -c "$src" -o "$obj/$(basename "$src").o"
    done
    "$cxx" "$obj"/*.o "$@" -o "$output"
}
