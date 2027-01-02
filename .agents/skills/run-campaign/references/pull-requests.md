# Pull requests of a campaign

How a single one is made, with its text, sizes and images, is in the skill `contribute-upstream`; the rules for both repositories are in `.agents/rules/delegation-and-unattended-qa.md`, section 2. This is what many of them add.

## On our fork

- A pull request to `loom-control` for each finished piece, merged by the main agent if the user said so for this campaign. Small pieces that can't be used alone are joined on an integration branch first.
- Order: the `gabrii/fm1-base` one is merged first, then the SPOOL-8 one whose `base` points to it. Until then a fresh clone can't fetch `base`.
- Its text says what was tried, and what wasn't and why: the numbers of the tests with their commit, the sizes of both editions, and the FM-1.
- Merge when the checks are done. If the change must go in before, say in the pull request which check was still running, and look at it afterwards.

## Upstream

- **As few as the reviewer needs.** All corrections of a campaign go into one pull request for each repository, and every feature into one of its own. Ask the user which corrections are worth sending: a case that nobody can reach stays in our fork.
- **First on our fork, then upstream.** The user sees each one as a draft on our fork's `main`. Upstream only gets it after the user approved that one. An approval of one isn't an approval of the next, nor of later changes to an open one.
- **A branch that upstream is reviewing stays as it is.** What is found later waits until it is merged, or goes in after the user's word, with the text corrected in the same step.
- While it waits: a line in the tracking document, and `upstream_watch.sh` in the background. When it is merged, take upstream's version into `loom-control`, drop ours, and keep only what the fork has in addition.
- Before the next one, look for new commits upstream; what you are about to send may be there already.
- A red check that isn't about the change is told to the user with its reason. Only upstream can start its checks again, and a comment there is the user's to write.
