# Set

The one place that says which commit of each project builds together, with the SHA-256 of every file those builds
made, and the platform they build against: the JDK builds for Linux and Windows, Gradle and Cleanroom. It also holds
the Gradle plugins the projects apply (`set.base` and `set.cleanroom`, in `build-logic/`). It is in development.

`set.json` (schema 1) holds:

- `projects.<name>`: a project's line: its branch, the commit on it, and its files (`artifacts.<name>`: SHA-256,
  file name, the glob that finds it, the check that builds it). A line carries `url` only for a public repository.
- `third.<name>`: a third-party file, by coordinate or URL, with its SHA-256 and licence.
- `platform`: the JDK build per major for each operating system, the Gradle distribution, Cleanroom and
  CleanroomGradle versions and the plugin repositories.
- `holds.<project>[:<artifact>][@<consumer>]`: one artifact, or one consumer's view of a project, kept on another
  commit, with a reason and the date it began.
- `doctor.exempt`: paths a check for copied pins leaves alone.

Lines move only by landing (`wb land` in Workbench): the landed commits' checks pass, their files are kept by
SHA-256, and one commit here records the move, after which each project's set-named branch is fast-forwarded to
its line. A commit here is never written by hand.

## Building without Workbench

A project builds from a plain clone with `./gradlew build`. Its `set.pin` names a revision of this repository, which
the project's `settings.gradle` fetches once into the Gradle user home. `-Pset.dir=<folder>` builds against a local
clone of this repository instead (a relative path is the project's). A file the set names that is not in a Store comes
from the mirror, a public copy of the Store's `files/<sha256>/<file>` layout (`-Pset.mirror`, default
https://maven.orthrus.cc/store/), and is kept only when its SHA-256 is the one `set.json` gives.
`-Pset.with.<project>=<folder>` uses your own build of a sibling instead.
A JDK the platform names that the machine lacks is downloaded by Gradle from the platform's URL.

To build siblings yourself, clone each beside this repository in a folder named after its line in `set.json` (the
`gtceur` line is GTCEu: Reloaded) and run `python tools/checkout.py [<project> ...]`: it checks each out at the commit
`set.json` names, or at the published commit whose `Source-Commit` line names it when the repository does not carry the
history. A build made with a stand-in is a development build: its bytes are not checked against the set.

`python tools/check_set.py` checks `set.json` against the schema.

## License

[Apache License 2.0](LICENSE). The third-party files `set.json` names keep their own licences, recorded beside each.
See [NOTICE](NOTICE).
