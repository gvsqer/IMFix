# IMFix

A Minecraft plugin for Paper 26.3 and Java 25. In configured worlds, it allows multiple valid position packets between `ClientTickEnd` packets. Use `settings.prevent-invalid-packet-kicks` to control filtering of invalid packets.

## Installation

1. Copy `IMFix-26.3.jar` into the `plugins` directory and start the server.
2. List your world names under `settings.worlds` in `plugins/IMFix/config.yml`. World names are case-sensitive.
3. Run `/imfix reload`, then `/imfix status`.

The `reload`, `status`, and `debug` subcommands require the `imfix.admin` permission, which server operators have by default.

## Building

Install JDK 25. Place `paper-26.3-273.jar` in the `paper-runtime` directory at the project root. From that directory, run the following command to prepare the `versions` and `libraries` directories needed for compilation.

```sh
java "-Dpaperclip.patchonly=true" -jar paper-26.3-273.jar
```

Return to the project root and run `gradle clean jar`. The built plugin is saved to `build/libs/IMFix-26.3.jar`. If your Paper files are in a different directory, pass its path with `-PpaperRoot=<path>`.

On Windows, you can build the plugin with `powershell -ExecutionPolicy Bypass -File .\build.ps1`. The script locates the JDK through `JAVA_HOME` or `PATH` and writes the JAR to `build/IMFix-26.3.jar`. Use `-PaperRoot <path>` to specify a different Paper directory.
