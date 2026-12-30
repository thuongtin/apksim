# A service plugin is loaded only for `--plugin` on the command line

- PR: #105
- Why: a plugin JAR is Java code that runs inside the process, so it must be the choice of whoever types the launch.
  Upstream refuses `--plugin` in saved files, serve, beam and MCP, but its property (`apksim.plugin.N`) still arrived
  through a saved `--jvm` line and through the JVM's environment variables. Those pass the launcher's filter, `instance
  start` hands them on, and a standby started with one would load the plugin in every launch it takes.
- Behavior to keep:
  - The launcher stops with status 2 and says to use `--plugin` when `--jvm`, typed or from a saved file, or
    `JAVA_TOOL_OPTIONS`, `JDK_JAVA_OPTIONS` or `_JAVA_OPTIONS` holds `apksim.plugin.N`. A standby being started does too.
  - `apksim instance start` and the manager start an instance without a plugin, and take no option that names one.
  - A launch with a plugin is cold, leaves no standby and neither uses nor builds an app's own startup cache.
  - The sandbox gets no rule for the JAR: one in a folder it closes (`~/.ssh`, `~/Documents`) cannot be read.
  - A release archive does not carry `work/plugin-api.jar`: it is for compiling a plugin in a checkout.
  - Not held: a file that a JVM option names (`-XX:VMOptionsFile`, or an `@FILE` of arguments: `--jvm @FILE` and
    `JDK_JAVA_OPTIONS=@FILE`), which can also name a Java agent.
- Touches:
  - Upstream files changed:
    - `apksim`: the `case` after `PLUGIN_COUNT=0`, and `--jvm`
    - `scripts/check-launch-config.sh`: `no_plugin`
    - `scripts/art-sandbox-check.py`: "raw JVM properties grant no file access" expects the refusal
    - `docs/internals/launch.md`: `--plugin`
    - `docs/internals/scripts-docs-ci.md`: `check-launch-config.sh`
- Proof: the second after `scripts/build.sh` and `scripts/train.sh`:
  ```bash
  scripts/check-launch-config.sh
  scripts/service-plugin-check.sh
  ```
- On upstream sync: keep the refusals when upstream moves the option or renames the property (`Main.HAS_PLUGINS`). Drop
  them when upstream refuses the property outside `--plugin` itself.
- Depends on: none
