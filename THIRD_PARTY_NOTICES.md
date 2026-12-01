# Third-party notices

This project bundles or builds against the following third-party components. Their full license texts are in [`third_party/`](third_party/).

| Component | Use | License |
| --- | --- | --- |
| [openfanqie](https://github.com/J3n5en/openfanqie) | Fanqie guest protocol and chapter decryption, bundled and run on-device with QuickJS | MIT |
| [QuickJS](https://bellard.org/quickjs/) | Embedded JavaScript runtime for the bundled client (downloaded and verified at build time) | MIT |
| [buffer](https://github.com/feross/buffer) | Browser-side Buffer used by the bundled client | MIT |
| [base64-js](https://github.com/beatgammit/base64-js) | Dependency of buffer | MIT |
| [ieee754](https://github.com/feross/ieee754) | Dependency of buffer | BSD-3-Clause |
| [esbuild](https://esbuild.github.io/) | Build-time bundler, not shipped in the APK | MIT |
| Fanqie web-font character facts (`src/fontDecrypt.ts` of `mcp-server-fanqie`) | Mapping for encrypted chapter text | MIT, see `assets/THIRD_PARTY_NOTICES.txt` |

Fanqie is a trademark of its respective owner. This is an unofficial, non-commercial technical project and is not affiliated with or authorized by Fanqie. Content copyright belongs to the original rights holders.
