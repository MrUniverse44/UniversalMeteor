# License, attribution and contributing

UniversalMeteor is licensed under the **Apache License, Version 2.0 (Apache-2.0)**. It is a permissive open-source license for personal projects, commercial products, libraries, plugins and backend services. Components distributed under other licenses retain their own terms.

## Using UniversalMeteor

The license permits using, modifying, distributing and selling software containing UniversalMeteor. It includes an express patent grant subject to its terms. The independent code of a project that uses UniversalMeteor does not automatically have to be published under Apache-2.0.

When redistributing UniversalMeteor or a derivative of it, comply with section 4 of the license, including preserving applicable copyright and attribution notices, providing the license text, and indicating modified files where required. The distribution's `NOTICE` contains the project attribution. Keep it readable in the distributed notices, documentation or appropriate credits location. Third-party libraries, SDKs and native components remain subject to their respective licenses and may have additional obligations. The experimental Lineage adapter depends on a third-party AGPL-3.0 API and is source-only pending a license and runtime compatibility review. Do not distribute that adapter or SDK merely on the assumption that Meteor's license overrides third-party terms.

For dependent projects, please give visible credit in a README, documentation or About page. A suggested attribution is:

> This project uses [UniversalMeteor](https://github.com/MrUniverse44/UniversalMeteor), created by MrUniverse44 (BlueSlime).

If you publish or redistribute a product incorporating Meteor, include the required license and notice files with your distribution, even if you use a shaded (fat) JAR. Respect third-party licenses independently.

The README credit is encouraged for every use. Apache-2.0 does not require someone to publish an acknowledgement merely to run the library privately or use its API without redistributing it. The attribution obligations are the ones in the license, not an additional advertising clause. The license also does not grant general permission to use the project's trademarks or imply its endorsement.

Read the authoritative [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0.html). The project checkout includes `LICENSE` and `NOTICE` at its root. The copies alongside these Wiki pages are provided for convenient migration to GitHub.

## Contributing changes

Pull requests are welcome. Before investing substantial time in a large API redesign, open an issue describing the use case and target modules; for small fixes, a focused PR is sufficient.

1. Fork the repository and create a branch from the maintained target branch.
2. Keep the change small and consistent with the module boundaries. Choose the narrowest API and declare necessary dependencies explicitly.
3. Preserve the existing copyright and project credits. Document public contracts, thread affinity, ownership and failure semantics where useful. Use four-space indentation, descriptive names, explicit control blocks and multi-line signatures where appropriate.
4. Add or update unit tests and, for external engines or native platforms, explain how the behavior is verified. Do not publish private credentials or copy SDKs or generated JARs into the repository.
5. Run the structural checks and Maven tests from the project root:

   ```bash
   python3 tools/verify-reactor.py
   python3 tools/generate-module-catalog.py --check
   python3 tools/verify-wiki.py
   ./mvnw -B -ntp clean verify
   ./mvnw -B -ntp -Pintegrations,experimental,future clean verify
   ```

   On Windows, use `.\mvnw.cmd` and `py -3`. If a module dependency changed, regenerate the catalogs with `python3 tools/generate-module-catalog.py` before running the check. Specialized SDKs, native libraries and integration servers may need a separate environment.
6. In your PR, describe the problem, the proposed solution, compatibility impact, performance implications (if any), and tests run. Mention any known limitations rather than claiming unsupported platforms work.

By intentionally submitting a contribution for inclusion in the Apache-2.0-licensed project, section 5 applies unless explicitly stated otherwise. Submit only code or documentation you have the right to contribute. Retain third-party notices and identify external sources or dependencies.

## Reporting a defect

Open an issue with the Meteor version/commit, Java version, platform and exact runtime version, minimal reproduction, expected result and relevant error. Redact tokens, passwords, database connection URLs and any player-identifying information. For a security-sensitive defect, contact the maintainers privately through a verified repository channel before disclosing exploitable details.

[Home](Home) · [Project repository](https://github.com/MrUniverse44/UniversalMeteor)
