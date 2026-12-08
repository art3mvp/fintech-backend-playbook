# Behavioural interview preparation

Back to [README](README.md). Fill in: [templates/story-bank.md](templates/story-bank.md).

Behavioural rounds test whether your **past behaviour** predicts the behaviour the role needs (ownership,
collaboration with Product/Operations, handling pressure, learning). The interviewer usually has a
rubric with a few competencies and is listening for **specific evidence**: what *you* did, why, and what
happened. Hypothetical answers ("I would...") score lower than real ones ("I did...").

> Rule for this repo: no stories are invented here. Every example below is a *shape*, not a fact. Your
> stories must be real; prepare them in the story bank.

---

## 1. The STAR method

| Part | Content | Share of the answer |
|---|---|---|
| **S**ituation | Context in 1-3 sentences: team, product, what was at stake | ~10-15% |
| **T**ask | Your responsibility or the goal; what made it hard | ~10% |
| **A**ction | What **you** did, step by step, and **why** you chose that; include how you worked with people | ~50-60% |
| **R**esult | Outcome, with a number if possible; what you learned; what you would do differently | ~20% |

Target length: **about 2 minutes**, then stop and let them ask follow-ups. Interviewers dig ("why did you
do that?", "what would you do differently?", "what did your manager think?"); a story you actually lived
survives follow-ups, a polished one does not.

Variants worth knowing: **STAR-L** (add *Learning* explicitly) and **CAR** (Challenge-Action-Result) for
shorter answers. They are the same idea.

### What a strong answer contains
- **"I", not only "we"**: credit the team, but make your own actions unmistakable.
- **The reasoning** behind actions ("I chose to roll back rather than fix forward because...").
- **Other people**: how you involved Product, Operations, colleagues; how you handled disagreement.
- **A result with evidence**: metric, time saved, incidents avoided, feedback received. If there is no
  number, give a concrete observable result ("the runbook was used in the next two incidents").
- **Reflection**: what you learned, what you changed afterwards. Self-awareness is a senior signal.
- **Right size of story** for the level: senior stories have cross-team impact, ambiguity, trade-offs.

### Common mistakes
- Long situation, tiny action ("the context was..." for 90 seconds).
- "We did X" throughout; the interviewer cannot tell what you did.
- No result, or "it went well".
- A "failure" story that is really a humble-brag ("my weakness is working too hard").
- Blaming others: Product, the previous team, a colleague, the company.
- Confidential details: client names, internal system names, numbers you are not allowed to share.
  Generalise ("a large payments platform", "roughly a few thousand transactions per second").
- Memorised scripts that sound recited; prepare bullet points, not paragraphs.
- Too technical for a non-technical interviewer, or too vague for a technical one: adjust depth.
- Answering a different question than the one asked. Repeat the question to yourself and answer *it*.

## 2. Picking your stories

Aim for **8-10 real stories** that you can bend to many questions. A good story usually has: a real
stake (customers, money, deadline), some ambiguity or conflict, a clear personal contribution, and a
result you can describe.

Process:
1. **Brainstorm raw material** from the last 2-4 years: projects, incidents, migrations, reviews,
   disagreements, things you learned fast, process changes, people you helped. Look at old PRs,
   tickets, performance reviews, chat history.
2. **Score each** on: impact, your personal role, recency, relevance to the target role (product, ops,
   cross-team, fintech), and whether you can tell it without confidential details.
3. **Map stories to questions** (matrix in the [story bank](templates/story-bank.md)): each typical
   question should have at least one primary story and one backup; no single story should cover more than 3-4 questions.
4. **Write STAR bullets** for each, then **say them out loud in English** and time them. Record yourself
   once; you will hear filler words and missing results.
5. **Prepare the follow-ups**: "What would you do differently?", "What did others think?", "What was the hardest part?"

## 3. Typical questions and what they are really testing

| Theme | Typical wording | What they listen for |
|---|---|---|
| **Conflict** | "Tell me about a conflict with a colleague." | You addressed it directly and respectfully, understood the other view, focused on the goal, relationship intact or better |
| **Failure** | "Tell me about a time you failed / made a mistake." | Real failure, owned without excuses, fast mitigation, concrete learning, changed behaviour/system afterwards |
| **Tight deadline** | "Tell me about delivering under pressure." | Explicit scope trade-offs, communication of risk early, quality protected where it mattered, no heroics as the default |
| **Disagreement with Product** | "Tell me about disagreeing with a product decision." | Understood the business goal, brought data and options, respected who decides, disagree and commit, outcome measured |
| **Production incident** | "Tell me about a production incident you handled." | Calm, mitigate first, communication, clear role, root cause, follow-up actions done, blameless |
| **Influencing without authority** | "Tell me about convincing others to adopt something." | Started from a shared problem, pre-wired, small experiment, evidence, others' input, credit shared |
| **Learning fast** | "Tell me about learning a new technology/domain quickly." | Structured approach (docs, experts, small experiments), delivered something real, knew limits, shared learning |
| **Improving a process** | "Tell me about improving how your team works." | Spotted a recurring pain, measured it, proposed, piloted, measured again, made it stick |
| **Helping a colleague** | "Tell me about helping someone grow / unblocking someone." | Empathy, teaching rather than doing, the other person's result, your own learning |
| **Using AI tools responsibly** | "How do you use AI in your work? Tell me about a time it went wrong / you caught an issue." | Concrete usage, verification and testing, ownership of output, data/security awareness, knowing when not to use it |
| **Ownership** | "Tell me about something you took on that wasn't your job." | Noticed a gap, took initiative, followed through to completion |
| **Ambiguity** | "Tell me about a project with unclear requirements." | Turned ambiguity into a problem statement, questions, small steps, validated assumptions |
| **Feedback** | "Tell me about feedback you received / gave." | Specific, acted on, closed the loop; SBI when giving |
| **Customer focus** | "Tell me about improving something for users." | Knew the user, measured the effect |
| **Why this company / role / move?** | "Why do you want to move to investing?" | Genuine motivation, knowledge of the product, transferable skills (section 4) |

Notes on two of them:
- **AI tools**: show balance. A strong answer describes a workflow (what you delegate, how you specify,
  how you review and test), a moment where you caught a wrong or insecure suggestion, and the rule you
  follow about confidential code/data (follow company policy). Avoid both extremes: "AI writes everything"
  and "I never use it".
- **Failure**: choose something real and meaningful but not catastrophic, where the learning is clear and
  you can show what you changed afterwards. Ideally the change was systemic (a test, a check, a process).

## 4. Moving from a payments domain to investing: framing transferable experience

Interviewers will wonder: "Does this person understand our domain, and how fast will they ramp up?"
Answer that before they ask, with honest bridges, not claims of expertise you do not have.

**What transfers directly from payments to a retail broker** (talk about these with your own examples):

| Payments experience | Why it matters in investing |
|---|---|
| Money correctness, `BigDecimal`, rounding rules, currencies | Cash balances, order amounts, fees, FX conversion are the same discipline |
| Idempotency and exactly-once *effects* on retries | Order placement, cash reservation, recurring executions |
| State machines for transactions (initiated → authorised → settled → failed/returned) | Order lifecycle (NEW → VALIDATED → ROUTED → FILLED/CANCELLED/REJECTED), settlement |
| Reconciliation with external parties, handling breaks | Reconciling trades and positions with brokers/custodians |
| Cut-off times, business calendars, batch windows | Market hours, trading calendars, settlement cycles |
| Regulation, audit trails, data protection, strong security culture | Investor protection rules, record keeping, best execution |
| High availability, incident handling with financial impact | Trading at market open, volatility spikes |
| Integrating with external networks/schemes via adapters | Integrating with exchanges, brokers, market-data vendors |
| Event-driven microservices, Kafka, async flows | Same architecture style |

**What is genuinely new** (say you are learning it, and how): order types and execution, market data,
positions and valuation, corporate actions, settlement cycles for securities, investor-protection rules
(e.g. suitability/appropriateness, costs and charges disclosure in the EU), product types (ETFs, stocks,
funds). Showing that you already studied the basics is a strong signal of curiosity.

**Framing formula**: *"In payments I worked on [category of problem, no employer names]. The core
challenges were [correctness / idempotency / reconciliation / availability]. In investing the domain
vocabulary is different, but those challenges are the same, for example [order placement retries ≈
payment retries]. What I'm actively learning is [order execution / market data / ...], and I've been
[studying it / building a small project / taking a course]."*

Do:
- Use generic descriptions ("a high-volume payments platform at a large financial institution" is usually fine; check your
  contract and avoid names if unsure; never share internal details or numbers that are not public).
- Connect your motivation to the product: helping people invest, long-term wealth, the engineering challenges.
- Mention structured learning you are actually doing (courses, side projects) only if true.

Do not:
- Pretend to have trading or quant experience you do not have; interviewers check with follow-ups.
- Criticise your current employer or domain as a reason to leave.
- Over-explain payments jargon; translate it.

## 5. Questions to ask the interviewers

Ask 2-4 thoughtful questions per interview; pick based on who the interviewer is. Avoid questions
answered on the careers page.

**Team and product**
- What is the team responsible for, and what are its main goals for the next 6-12 months?
- How do you measure whether a feature was successful? Can you give an example of a recent one?
- How do Product and engineering work together here? Who decides scope and dates?
- What does a typical week look like for an engineer on this team?
- How is the team distributed across locations, and how do you handle time zones and overlap?

**Engineering practices**
- How often do you deploy to production? How long from merge to production?
- How do you use feature flags and experiments?
- How are architecture decisions made and recorded? Is there an RFC/ADR culture?
- How do you handle technical debt? Is there dedicated capacity?
- What does the testing strategy look like (unit, integration, contract, end-to-end)?

**On-call and operations**
- Do engineers run what they build? What does the on-call rotation look like, and how often are people paged?
- How do incidents and post-incident reviews work? Can you share an example of a change that came out of one?
- How do engineers work with Operations and customer support?

**AI tooling**
- Which AI tools do engineers use day to day, and what guidelines exist for them?
- How has AI changed your code review or testing practices?
- Are there areas where you deliberately do not use AI tools?

**Growth and the role**
- What would success look like for this role after 6 months?
- What is the biggest challenge the team is facing right now?
- How do engineers grow here, technically and towards leadership?
- What do you enjoy most about working here, and what would you change?

**Closing**
- Is there anything in my background that makes you hesitant, that I could clarify?
- What are the next steps in the process?

## 6. Researching the company and its product before the interview

Budget: 2-3 hours. Outcome: a one-page note.

1. **Use the product.** Download the app, open a demo or real account if possible, go through onboarding,
   look at order placement, recurring plans, portfolio views, fees page. Note two things you like and one
   you would improve (say it constructively).
2. **Business model and markets**: which countries, which products (stocks, ETFs, funds, crypto, savings),
   how they make money, recent launches, licences and regulators they operate under (usually on the website footer or legal pages).
3. **Engineering signals**: engineering blog, conference talks, open-source repos, job descriptions
   (the tech stack and the words they repeat, e.g. "product engineer", "ownership", "AI").
4. **Recent news**: funding, expansion, new products, leadership changes. Avoid speculation and gossip.
5. **Reviews with care**: app store reviews show user pains; employee review sites are noisy, use them
   only for questions, not conclusions.
6. **The job description line by line**: map each requirement to one of your stories or skills; note the
   gaps and how you will address them honestly.
7. **Prepare "why this company"** in three sentences: product/mission, engineering challenges, your fit.
8. **Interviewers**: check their public professional profile for role and focus, not personal details.

## 7. On the day

- Have the story-bank matrix and your questions on one page next to you (for video interviews).
- Ask for a moment to think if needed; see [english-for-meetings.md](english-for-meetings.md) for phrases.
- If you do not have a story for a question, say so and offer the closest one, or explain how you would
  approach it. Honesty beats a stretched story.
- After each interview, write down the questions you were asked and how you answered; update your bank.
