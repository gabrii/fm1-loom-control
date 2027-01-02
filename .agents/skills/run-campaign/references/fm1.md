# The FM-1 in a campaign

The rules on `SEL`, silence, backups, `verify_hw.py` tiers and flash wear are in `.agents/rules/delegation-and-unattended-qa.md`, section 3. This is what sharing it adds.

## A run

A run is **one script**, started with `fm1.sh WHO SCRIPT`. The next run starts the second it ends, whoever owns that, so it can't count on what was there before or leave something for later:

1. MASTER to 0.
2. Check that projects, presets and samples are as in the campaign's backup, and that no crash is saved (`base/tools/fm1_remote.py crashes`). If not: stop. It is somebody else's finding.
3. Install the firmware it needs; another run may have left a different one.
4. Test. After each part look for a crash, and for silence on the line; after one, nothing more is sent.
5. Put back the campaign's firmware, and the projects, presets and samples if the test changed them. Read them back and compare byte by byte.
6. MASTER at 0, and an exit code that says whether the test **and** the putting back went well.

**Before it gets the FM-1:** the packages are built (`QUEUE=express heavy.sh ...`), the host simulators it uses are there, and the whole script was rehearsed against the simulator or fake programs. Runs have failed in their first seconds because a file was missing, and then the FM-1 stood still while it was built.

**Length:** under 20 minutes. Split a longer one where a fresh install does no harm, and save what it measured after each part, so that one failed check doesn't cost the whole run. When a part fails, run that part again, not all.

**Check scripts age.** Before a long run, look up the page names, row names and messages that the script expects in the firmware it will meet.

## What nobody does without the user's word

- Cut the power or the cable on purpose, or restore the whole flash. Say what can be lost and how it is brought back; do it last, after a rehearsal and a fresh agent's review, with a full backup of that same FM-1.
- Anything that needs something the user doesn't have, such as an SD card. Test that edition in the simulator (`tests/card/run.sh`, `tests/mirror/run.py`) and by the sizes of its release build, and write "not tried on a real FM-1 with a card" into the report and the pull request.

## When it stands still

`status.sh` says since when and what ran last. The usual reasons: no run is ready (give the next one in `fm1_queue.md` its missing piece), its build waits behind others (`QUEUE=express`), or an agent waits for a word that it doesn't need.
