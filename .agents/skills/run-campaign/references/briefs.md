# The brief of an agent

A fresh agent knows only its brief. Write it to `briefs/NAME.md` in the campaign's folder, and start the agent with one sentence that points to it and to `briefs/RULES.md`. A brief that can't be written clearly is a task that isn't understood yet.

- **Goal:** what a user can do afterwards, in one or two sentences.
- **Start:** the branch to start from, the name of the new branch, where its worktree goes. Say whether `base` needs a branch too.
- **Read first:** the files, the reports and the decisions that matter, by path. Don't retell them.
- **Yours and not yours:** the files it may change, and who owns the shared ones.
- **Decided already:** what the user or an earlier step settled, and what was tried and dropped. Otherwise it is discussed again.
- **Done means:** the checks, by command, with what they must show. For the app, both the normal tests and those that are skipped without the real firmware's code.
- **The FM-1:** whether it has a run to make, what that run has to show, and its place in `fm1_queue.md`.
- **Report:** to `reports/NAME.md` when it is long; the sections are in the rules.

## While it works

- Continue an agent that has the context; start a fresh one for a review, or when the old one has drifted.
- When two agents reach the same file or the same merge, decide at once who does it, and tell **both**.
- Send on what you learn. An agent can't know that a script was fixed, a branch has moved, or a question was answered.
- A rule that changes goes into `briefs/RULES.md` and as a message to the agents that are running: they have read the old one.
- Ask for what is missing in one message, with the number of the point. Several short ones are easily crossed.

## When it reports

Its report says what it believes. Read the diff, open the logs, look at the pictures, and only then call it done. "Waiting for its own background work" isn't done.
