# Third-party notices

SambaLite for the desktop is licensed under the Apache License 2.0 (see `../LICENSE`). Its packages
bring the following software of others.

| Software | Version | License |
|---|---|---|
| OpenJDK (the Java runtime in the packages) | 25 | GPL-2.0 with Classpath Exception |
| OpenJFX: javafx-base, javafx-graphics, javafx-controls | 25.0.5 | GPL-2.0 with Classpath Exception |
| SMBJ (`com.hierynomus:smbj`), with SambaLite's patch for AES-256 (`../smbj-patch`) | 0.15.0 | Apache License 2.0 |
| ASN-One (`com.hierynomus:asn-one`) | 0.6.0 | Apache License 2.0 |
| Bouncy Castle Provider (`org.bouncycastle:bcprov-jdk18on`) | 1.85.2 | MIT (Bouncy Castle License) |
| MBassador (`net.engio:mbassador`) | 1.3.2 | MIT |
| SLF4J API (`org.slf4j:slf4j-api`) | 2.0.18 | MIT |
| PDFium, built by github.com/bblanchon/pdfium-binaries (macOS: chromium/7920, the last for macOS 12; Windows and Linux: chromium/8218) | see left | BSD-3-Clause (PDFium), MIT (the build); the libraries in it under their own permissive licenses |

The license texts are in the runtime of each package, under `legal/`: those of OpenJDK by module
(`legal/java.base/` and so on, with the Unicode and CLDR licenses under `legal/jdk.localedata/`); those
of OpenJFX under `legal/javafx.base/` (GPL-2.0 with Classpath Exception) and `legal/javafx.graphics/`
(the libraries in it, such as the IJG JPEG library); MBassador's under `legal/mbassador/`; PDFium's and
those of what it is made of (FreeType, ICU, libjpeg-turbo, OpenJPEG, zlib and more) under
`legal/pdfium/`. SMBJ and ASN-One are under the Apache License 2.0, whose text is SambaLite's own in `legal/sambalite/LICENSE`; Bouncy Castle and SLF4J carry theirs in their jars (`META-INF/LICENSE.md`, `META-INF/LICENSE.txt`), beside the runtime.
