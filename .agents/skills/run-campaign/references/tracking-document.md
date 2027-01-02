# The tracking document

One document that the user can open at any time and see where things are, without reading the chat. It is private unless the user says otherwise; nothing in the repository links to it.

Its parts, in this order:

1. **Open decisions.** At the top, because it is what the user looks for. Each with the choice in plain words, what depends on it, and **a recommendation**. Work that doesn't depend on it goes on. When it is answered, move it to a list of decisions made, with the answer. If nothing is open, say "None".
2. **What only the user can do.** Reviews, uploads of images, accounts, keys, a hand on the FM-1. Each with a link and how long it takes. Only what can be done now.
3. **Progress.** A table with one line for each task: number, what it is, state, and a sentence on what is left. The states: Not started, In progress, In review, Blocked (by what), Done.
4. **Pull requests upstream.** A table with a line for each: link, what it does, its state (preview on our fork, draft, ready for review, merged, closed), and what follows when it is merged. A line stays until the pull request is merged or closed.
5. **The plan itself**, by phase, with the design of each part and what was decided.

How to keep it true:

- Change a line in the turn in which the thing changes. Before the user reads it, compare every state with `git`, `gh pr view` and `status.sh`. States go out of date without anyone noticing.
- "In review" has a reviewer: say who it waits for. "Blocked" has a reason.
- Small edits, one block at a time, and read the block again afterwards: automatic edits land in the wrong place at times.
- New findings that need a decision go into part 1, not only into the chat.
- Plain words. Agents' names, process numbers and paths of temporary files mean nothing to the reader.
