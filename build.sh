set -e
cd /home/claude/v1; export JAVA_TOOL_OPTIONS=; B=/opt/sdk/build-tools/36.0.0; J=/opt/sdk/platforms/android-28/android.jar; N=/opt/sdk/ndk/26.1.10909125/toolchains/llvm/prebuilt/linux-x86_64/bin
rm -rf out; mkdir -p out/cls out/apk/lib/armeabi-v7a out/apk/lib/arm64-v8a
$N/armv7a-linux-androideabi23-clang -shared -fPIC -O2 -Wall -Wno-unused-parameter -s -Wl,-soname,libs900port.so -o out/apk/lib/armeabi-v7a/libs900port.so jni/port.c
$N/aarch64-linux-android23-clang -shared -fPIC -O2 -Wall -s -Wl,-soname,libs900port.so -o out/apk/lib/arm64-v8a/libs900port.so jni/port.c
$B/aapt2 compile --dir res -o out/res.zip
$B/aapt2 link -I $J --manifest AndroidManifest.xml -o out/base.apk out/res.zip
javac -nowarn -source 8 -target 8 -Xlint:-options -bootclasspath $J:$B/core-lambda-stubs.jar -d out/cls src/org/s900/radio/*.java 2>&1 | grep -v warning || true
$B/d8 --release --min-api 23 --lib $J --output out/apk $(find out/cls -name '*.class')
cp out/base.apk out/u.apk; (cd out/apk && zip -q -r ../u.apk classes.dex lib)
$B/zipalign -f 4 out/u.apk out/a.apk
[ -f test.jks ] || keytool -genkeypair -keystore test.jks -storepass android -alias t -keyalg RSA -keysize 2048 -validity 9000 -dname CN=S900RXTest 2>/dev/null
$B/apksigner sign --ks test.jks --ks-pass pass:android --out out/S900-Radio.apk out/a.apk
$B/apksigner verify --print-certs out/S900-Radio.apk | head -1; ls -l out/S900-Radio.apk
