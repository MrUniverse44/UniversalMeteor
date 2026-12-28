# Contributing to UniversalMeteor

Contributions are welcome. Read the [developer guide](docs/License-and-Contributing.md) and [module architecture guide](docs/Architecture-and-Modules.md) before starting.

- Submit focused pull requests with tests and a clear description of what changed.
- Respect the modular boundaries, native thread affinity and lifecycle ownership of the code.
- Keep existing copyright and attribution notices. Submit only work you are entitled to contribute.
- Run the reactor checks and Maven tests with Java 25:

```bash
python3 tools/verify-reactor.py
python3 tools/generate-module-catalog.py --check
python3 tools/verify-wiki.py
./mvnw -B -ntp clean verify
./mvnw -B -ntp -Pintegrations,experimental,future clean verify
```

For new module or dependency declarations, regenerate the catalogs before checking them.

For personal or commercial dependent projects, the preferred credit is:

> This project uses [UniversalMeteor](https://github.com/MrUniverse44/UniversalMeteor), created by MrUniverse44 (BlueSlime).

Use and redistribution are governed by the root [LICENSE](LICENSE) and applicable [NOTICE](NOTICE) obligations.
