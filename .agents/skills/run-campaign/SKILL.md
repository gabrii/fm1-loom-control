---
name: run-campaign
description: >-
  Run a large piece of work on SPOOL-8 with several agents at once: many features or fixes
  over the firmware, the app and the site, tests on one real FM-1 and one Mac shared between
  all of them, a tracking document, and pull requests on our fork and upstream. Use when the
  user gives a batch of work to carry out (mostly) unattended, asks for parallel agents in
  worktrees, or asks why the FM-1, the builds or an agent stand still.
---

# Run a campaign

One main agent plans, reviews, merges and writes the pull requests. Every other agent has one workstream, one worktree and one branch. They share one FM-1 and one Mac, so most of what goes wrong is waiting that nobody sees. The scripts in `tools/campaign/` make the waiting visible; these steps say how to use them.

For one feature or one fix, use `ux-control-change`, `contribute-upstream` or `optimize-firmware` alone. They also hold the details of each kind of work here.

What the user says for a campaign (which models, what may be merged, what waits for them) goes before the defaults in this skill and in `.agents/rules/delegation-and-unattended-qa.md`.

More, where a step needs it: [the brief of an agent](references/briefs.md), [the rules for all agents](references/agent-rules.md), [the FM-1](references/fm1.md), [the tracking document](references/tracking-document.md), [pull requests](references/pull-requests.md).

## 1. Plan before anyone starts

- Split the work by **files**, not only by topic: two agents that write the same file cost a merge each. Name the owner of each shared file (the app's main screen, `app/app.h`, `README.md`); the others put the lines they need there into their report.
- Put the parts in phases: what others build on first (interfaces, messages, formats), then the parts side by side, then the joining. Give joining to one agent and say so to the others, or two of them do the same merge.
- List what only the user can decide. For each, work out a recommendation, and go on with all that doesn't depend on it.
- Write the tracking document now, not at the end ([how](references/tracking-document.md)): the user follows the campaign there.

## 2. Make the campaign's folder

```sh
tools/campaign/init.sh            # prints the folder: build/campaign of the main checkout, or CAMPAIGN_DIR
```

It holds the queues, the logs, the briefs and the reports, and a copy of the scripts in `bin/`. Give agents the full path of that `bin/`: a branch from `upstream/main` has no `tools/campaign/`. Nothing in the folder is committed. To change a script while the campaign runs, change it in the repo and run `init.sh` again: it swaps the files, where an edit in place would break a copy that is running.

| Script | What for |
|---|---|
| `heavy.sh CMD...` | every build and test suite: waits for a slot, then runs it |
| `fm1.sh WHO CMD...` | every command that talks to the FM-1: waits for its turn, logs it |
| `status.sh [--cpu]` | who has what, who waits, and when each agent last did something |
| `watch_all.sh` | the alarm: ends, and so wakes you, when something stands still |
| `suite.sh NAME DIR CMD...` | a suite with its log, and what the log really says |
| `app_tests.sh [--quick] [WORKTREE]` | the app's tests on its three platforms, with what was skipped |
| `upstream_watch.sh OWNER/REPO#N...` | ends when one of our upstream pull requests changes |

`tests/host/campaign_test.sh` tests them, in about 20 seconds.

## 3. Back up the FM-1, once

`tools/perf/verify_hw.py backup-user`, and the user's samples with `tools/loom_samples.py backup`, before the first run. All later runs compare with these files and nothing writes over them ([the FM-1](references/fm1.md)).

## 4. Brief and start the agents

- One **rules file** for all (`briefs/RULES.md`, which `init.sh` fills from [agent-rules.md](references/agent-rules.md)) and one short **brief** each ([how](references/briefs.md)): what is the same for everyone is corrected in one place.
- Each works in a worktree and branch of its own. They commit; only you push, open pull requests and merge.
- Write a line `NAME FILE` into the campaign's `agents` for each, with the output file that your tool names for it. Take the line out when the agent is done, or the alarm goes off for it.

## 5. Start the alarm, and start it again each time

```sh
CAMPAIGN/bin/watch_all.sh         # in the background; restart it after each alarm
```

It ends when the FM-1 is idle with work waiting, a free slot isn't taken, a job uses no CPU, or an agent does nothing for 15 minutes. Without it all of these look like work in progress: an hour of the FM-1 was lost that way, and a test in which two programs waited for each other would never have ended.

**Look before you say it.** "The FM-1 is in use", "the tests are running" and "this is in review" are statements about now. Run `status.sh`, `git log` or `gh pr view` first, every time.

## 6. Keep the Mac busy, not buried

- All builds and suites go through `heavy.sh`. A suite starts its simulators on every core at once, and several together have frozen the Mac.
- `slots/QUEUE` in the folder says how many run at once. A change reaches the jobs that wait already; there is no need to restart them.
- **Suites:** open a second slot when `status.sh --cpu` shows 30% idle or more, and close it again when it doesn't. Measure; a fixed number is wrong half of the time.
- A build that the FM-1 waits for: `QUEUE=express heavy.sh CMD...`. Otherwise the FM-1 stands still behind somebody's app build.
- Put a time limit on any step that starts another program and talks with it. Give large inputs as a file, not through a pipe.

## 7. Keep the FM-1 busy

- Nobody owns it. Who has a run ready starts `fm1.sh`, which lets one through at a time, in order. Lent to one agent "until it is done", it stood idle while that agent was thinking.
- Keep `fm1_queue.md` as the order of what comes next. `status.sh` shows its first open line, and the alarm only counts an idle FM-1 while there is one.
- A run is one script that stands on its own, rehearsed in the simulator, under 20 minutes, and it leaves the FM-1 as it found it ([how](references/fm1.md)).

## 8. Review while the tests run

Read each diff yourself as soon as it is committed. Then a branch can go in the minute its tests pass, and a fault is found before an hour of tests on it.

- Read the whole diff, the new tests, the pictures and the size numbers, not only the report.
- **A result counts only with the number of tests, the number skipped, and the commit it ran on.** Open the log or the result files. Wrappers have ended with 0 although tests failed; a run that didn't compile has reported 0 failures; another counted the result files of the run before.
- **A skipped test isn't a passed one.** Find out what it needs and run it with that. A failing test has been hidden behind "18 skipped".
- When a check fails, ask first whether the check is out of date: one looked for pages by names that the firmware had changed.
- Something dangerous (it writes the firmware, can lose projects, can leave an FM-1 that doesn't start) gets a second review by a **fresh agent** that has the code and the promises, not your opinion.

## 9. Merge in small steps

- Merge branches into an integration branch as soon as they are ready, and run the tests on the result: git reports no conflict when one side changes a type that the other side compares with `null`.
- Tell every agent that builds on it that it moved, and who makes which merge.
- To `loom-control` always by pull request, which you may merge yourself if the user said so ([pull requests](references/pull-requests.md)). Push `base`'s branch before the one that points to it.
- **Wait for the checks before you merge.** If one is red, read why: a download that timed out and an audit of somebody else's package aren't this change's fault, but the reader of the pull request can't see that. Say so to the user, with what would help.

## 10. Keep the document true

Change a label in the same turn as the thing itself, and check all labels against git and GitHub whenever the user is about to read them. "In review" with nobody reviewing is worse than no label.

Report to the user in a few lines: what was merged, what was found, what waits for them. Say what wasn't tested, in the same place as what was.

## 11. End the campaign

1. The queues are empty (`status.sh`), no agent is running, `fm1_queue.md` has no open line.
2. The FM-1 has the user's firmware, projects, presets and samples again, compared byte by byte with the first backup; then `verify_hw.py restore-user` or `unmute` gives MASTER back to its knob.
3. All branches are merged or listed in the document with the reason; upstream pull requests stay in its table, and `upstream_watch.sh` runs, until they are merged or closed.
4. Worktrees and temporary folders that you made are removed. Look into each first: an uncommitted change may be the only copy.
5. What was learned goes into this skill, the rules or the other skills.
