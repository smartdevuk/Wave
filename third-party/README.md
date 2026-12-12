# Jump3r 1.0.5

The app includes the unmodified `de/sciss/jump3r/mp3` and `de/sciss/jump3r/mpg`
class files from [Maven Central](https://repo.maven.apache.org/maven2/de/sciss/jump3r/1.0.5/).
The desktop CLI and high-level Java Sound wrappers are omitted. The bundled
`jump3r-1.0.5-sources.jar` contains the full upstream source with its original
notices. See [Jump3r.txt](Jump3r.txt) and [LGPL-2.1.txt](LGPL-2.1.txt).

| Upstream file | SHA-256 |
| --- | --- |
| jump3r-1.0.5.jar | 89a5894eee514f9e86a61f01d59b2665af6eddcc25b01accc86514bae16f0054 |
| jump3r-1.0.5-sources.jar | bbd353fcb01d6192b7faf00939cbb4f65e31c6911de4972007af0dd9775614e9 |

To recompile or modify the library, use JDK 17 or 21 in the project root.
Extract the code, optionally edit the extracted sources, then recompile.

```sh
work="$(mktemp -d)"
unzip -q third-party/jump3r-1.0.5-sources.jar -d "$work/src"
mkdir "$work/classes"
javac --release 8 -encoding UTF-8 -d "$work/classes" \
  "$work"/src/de/sciss/jump3r/mp3/*.java "$work"/src/de/sciss/jump3r/mpg/*.java
jar cf app/libs/jump3r-1.0.5-core.jar -C "$work/classes" de
```

The app can also be relinked with a compatible replacement JAR at this same
path. Rebuild the APK as described in the project README and sign with your
own key. Android requires uninstalling an earlier version signed with a
different key before installing your new build, which clears local app data.
If redistributing the APK, include the matching Wave source package with the
library's source and notices.
