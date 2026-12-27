set -e
. "$(dirname "$0")/env.sh"; mkdir -p $P $E/b
c(){ n=$1; shift; [ -f $E/b/$n.ok ] && return; echo "== $n"; cmake -G Ninja -S $SRC/$n -B $E/b/$n $TC "$@" >$E/b/$n.log 2>&1 && ninja -C $E/b/$n -j2 install >>$E/b/$n.log 2>&1 && touch $E/b/$n.ok; }
cd $SRC
[ -d eigen ] || { python3 -c "import zipfile;zipfile.ZipFile('eigen.zip').extractall()"; mv eigen-5.0.1 eigen; }
[ -d gmp ] || { tar xf gmp.tbz; mv gmp-6.2.1 gmp; tar xf mpfr.tbz; mv mpfr-4.2.2 mpfr; }
[ -d boost ] || { tar xf boost.tgz; mv boost_1_84_0 boost; }
mkdir -p $P/include; cp -r eigen/Eigen eigen/unsupported $P/include/; cp -r cereal/include/cereal $P/include/
for d in cgal/*/include; do cp -r $d/. $P/include/; done
CCS="CC=$T/aarch64-linux-android31-clang CXX=$T/aarch64-linux-android31-clang++ AR=$T/llvm-ar RANLIB=$T/llvm-ranlib STRIP=$T/llvm-strip"
[ -f $E/b/gmp.ok ] || { echo "== gmp"; (cd gmp; git init -q .; git apply $E/../ref/ElegooSlicer/deps/GMP/0001-GMP_GCC15.patch || true; env $CCS CFLAGS="-O2 -fPIC" CXXFLAGS="-O2 -fPIC" ./configure --host=aarch64-linux-android --enable-shared=no --enable-static=yes --enable-cxx=yes --prefix=$P && make -j2 && make install) >$E/b/gmp.log 2>&1 && touch $E/b/gmp.ok; }
[ -f $E/b/mpfr.ok ] || { echo "== mpfr"; (cd mpfr; env $CCS CFLAGS="-O2 -fPIC" ./configure --host=aarch64-linux-android --enable-shared=no --enable-static=yes --with-gmp=$P --prefix=$P && make -j2 && make install) >$E/b/mpfr.log 2>&1 && touch $E/b/mpfr.ok; }
c png -DPNG_SHARED=OFF -DPNG_TESTS=OFF -DPNG_STATIC=ON
c jpeg -DENABLE_SHARED=OFF -DWITH_TURBOJPEG=OFF
c nlopt -DNLOPT_PYTHON=OFF -DNLOPT_OCTAVE=OFF -DNLOPT_MATLAB=OFF -DNLOPT_GUILE=OFF -DNLOPT_SWIG=OFF -DNLOPT_TESTS=OFF
c noise
c freetype -DFT_DISABLE_HARFBUZZ=ON -DFT_DISABLE_BROTLI=ON -DFT_DISABLE_BZIP2=ON -DFT_DISABLE_PNG=ON -DFT_DISABLE_ZLIB=ON
c tbb -DCMAKE_CXX_STANDARD=17 -DTBB_TEST=OFF -DTBB_STRICT=OFF -DTBBMALLOC_PROXY_BUILD=OFF -DTBBMALLOC_BUILD=ON
[ -f $E/b/boost.ok ] || { echo "== boost"; (cd boost; [ -x b2 ] || ./bootstrap.sh; echo "using clang : android : $T/aarch64-linux-android31-clang++ : <archiver>$T/llvm-ar <ranlib>$T/llvm-ranlib <compileflags>-fPIC ;" > uc.jam
 ./b2 -j2 -q --user-config=uc.jam --prefix=$P toolset=clang-android target-os=android architecture=arm address-model=64 abi=aapcs binary-format=elf link=static runtime-link=static threading=multi variant=release cxxstd=17 --layout=system boost.locale.icu=off boost.locale.posix=off -sNO_BZIP2=1 -sNO_LZMA=1 -sNO_ZSTD=1 -sNO_ZLIB=1 --with-system --with-filesystem --with-thread --with-log --with-locale --with-regex --with-chrono --with-atomic --with-date_time --with-iostreams --with-program_options --with-nowide install) >$E/b/boost.log 2>&1 && touch $E/b/boost.ok; }
echo ALLDONE
