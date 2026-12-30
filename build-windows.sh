# Git Bash build. Set W to a folder holding jdk/, bt/ (build-tools), plat/ (android-28) and ndk/ (r26b). The signing key is kept there, outside this repository.
set -e
W=${W:?set W}; J=$(ls -d $W/jdk/*); B=$(ls -d $W/bt/*); A=$(ls -d $W/plat/*)/android.jar; N=$(ls -d $W/ndk/*)/toolchains/llvm/prebuilt/windows-x86_64/bin; O=$W/out
rm -rf "$O"; mkdir -p $O/cls $O/apk/lib/armeabi-v7a $O/apk/lib/arm64-v8a $W/key
F="-shared -fPIC -O2 -Wall -Wno-unused-parameter -s -Wl,-soname,libs900port.so"
"$N/clang" --target=armv7a-linux-androideabi23 $F -o $O/apk/lib/armeabi-v7a/libs900port.so jni/port.c
"$N/clang" --target=aarch64-linux-android23 $F -o $O/apk/lib/arm64-v8a/libs900port.so jni/port.c
"$B/aapt2" compile --dir res -o $O/res.zip
"$B/aapt2" link -I $A --manifest AndroidManifest.xml -o $O/u.apk $O/res.zip
"$J/bin/javac" -encoding UTF-8 -nowarn -source 8 -target 8 -Xlint:-options -bootclasspath "$A;$B/core-lambda-stubs.jar" -d $O/cls src/org/s900/radio/*.java
"$J/bin/jar" cf $O/c.jar -C $O/cls .
"$J/bin/java" -cp $B/lib/d8.jar com.android.tools.r8.D8 --release --min-api 23 --lib $A --output $O/apk $O/c.jar
(cd $O/apk && "$J/bin/jar" uf ../u.apk classes.dex lib)
"$B/zipalign" -f 4 $O/u.apk $O/a.apk
[ -f $W/key/s900.jks ] || "$J/bin/keytool" -genkeypair -keystore $W/key/s900.jks -storepass android -alias t -keyalg RSA -keysize 2048 -validity 9000 -dname CN=S900Radio
"$J/bin/java" -jar $B/lib/apksigner.jar sign --ks $W/key/s900.jks --ks-pass pass:android --out $O/S900-Radio.apk $O/a.apk
"$J/bin/java" -jar $B/lib/apksigner.jar verify --print-certs $O/S900-Radio.apk | head -2; ls -l $O/S900-Radio.apk
