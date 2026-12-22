# A control command that does not arrive is an error of the script that sent it

- PR: #36
- Why: `data-slot-check.sh` quits two instances back to back and now and then waited for the second for ever. bash's
  `/dev/tcp` connect fails with "Interrupted system call" when a child of the same shell ends during it, as the first
  instance just does; the message went to /dev/null and nothing was sent. `drive.py` and `ctl.py` printed an empty answer
  and ended with 0 when the instance was gone, and `apksim instance stop` took a refused connection for a quit.
- Behavior to keep:
  - `ctl` in `data-slot-check.sh` connects in a subshell, whatever its caller does. A quit that was not sent fails the
    check, which does not go on waiting for that instance.
  - `drive.py`, `ctl.py` and `both.py` end with 1 and a line on stderr when a command gets no answer. Only a `quit` that
    was sent may be answered by the end of the connection. What was typed is not in the message.
  - `apksim instance stop` asks again when its quit had no connection, and does not send a second one otherwise.
- Touches:
  - Upstream files changed:
    - `scripts/drive.py`: the loop over the commands
    - `scripts/ctl.py`: `main`, the connection and the loop over the commands
    - `scripts/both.py`: `sim`
    - `scripts/run-quick-checks.py`: the check's line
    - `docs/internals/scripts-docs-ci.md`: `drive.py`, the two checks
  - New files of the fork:
    - `scripts/control-senders-check.py`
    - `scripts/data-slot-check.sh`: `ctl`, `unasked`, `cleanup` (the file is from `device-pixels-and-named-slot.md`)
    - `scripts/instance.py`: `NotSent`, `control`, `stop` (the file is from `instance-command.md`)
    - `scripts/instance-check.py`: the stand-in's `deaf`
- Proof:

  ```bash
  python3 scripts/control-senders-check.py
  python3 -B scripts/instance-check.py
  ```
- On upstream sync: a script of upstream's that uses `drive.py` under `set -e` for a command that ends the app before it
  answers now stops there: give that call `|| true`. A new bash sender uses `ctl`'s subshell
  (`rg -n '/dev/tcp' scripts`). Droppable when upstream's senders pass the first command.
- Depends on: `device-pixels-and-named-slot.md`, `instance-command.md`
