# Contributing

Issues and pull requests are welcome.

- **Never include real family data.** Use invented names in tests, logs and screenshots. The demo family is Leo, Mia, Alex and Sam.
- Run the tests of the part you changed: `go vet ./... && go test ./...` in `server/`, `./gradlew test :app:testReleaseUnitTest` in `android/`.
- Fixing a behavior? Add a test that describes the situation.
- Write comments and screen text in English. Follow the Portuguese names already in the code, or use English for something new.
- The phone must go on working with the computer off. Rules about time stay out of the model.
- A new dependency, model or sound needs a license that fits, noted in `THIRD_PARTY_NOTICES.md`.

To change the images of the README, edit `docs/images/source/` and run `render.py`. The 3D base of the data flow comes from `docs/images/source/blender/data_flow.py`.

Found a security problem? Use "Report a vulnerability" in the Security tab instead of a public issue.
