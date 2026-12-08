# Behaviour-preserving refactoring

**Goal**: <e.g. extract validation from OrderService into OrderValidator> because <reason: size, testability, upcoming change>.

**This is a pure refactoring: no behaviour change.**

**Before starting**:
- Run `<full test command>` and record the result.
- If characterization tests are missing for <paths/behaviours>, add them first in a separate commit and show me.

**Rules**:
- Public signatures of <classes> stay unchanged.
- No new frameworks, patterns or dependencies.
- One logical step per commit; every commit compiles and passes tests.
- No renames, formatting changes or "improvements" outside the target code.

**If you find a bug**: do not fix it. Add it to a list at the end with file:line and a failing scenario.

**Output**: list of commits with one-line descriptions; test results before and after; the suspected-bugs list.
