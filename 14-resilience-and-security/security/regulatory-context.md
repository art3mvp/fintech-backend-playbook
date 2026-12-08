# Regulatory context for backend engineers at an EU/UK retail broker

> **Not legal advice.** This is the headline context an engineer should know so that they recognise when a change
> has regulatory weight and pull in compliance, risk or legal. Applicability depends on the firm's licences,
> countries, and the national transposition of EU directives. Facts below were checked against official sources
> in December 2026; re-check before quoting them, because this area moves.

## Why an engineer should care

Regulation shows up in engineering as concrete requirements: how fast you detect and report incidents, how you
test recovery, what you may outsource to a cloud provider and on what contract terms, how long you keep records,
how you authenticate payments, and how you delete personal data. In an interview, the senior signal is not
reciting articles; it is saying "this touches an important business service, so impact tolerance and incident
classification apply, and I would involve the resilience/compliance owners".

## EU: DORA (Digital Operational Resilience Act)

- **What**: Regulation (EU) 2022/2554, with the accompanying Directive (EU) 2022/2556. Entered into force on
  16 January 2023 and **applies from 17 January 2025**. As a regulation it applies directly in all member states.
- **Who**: a wide range of EU financial entities, including credit institutions, investment firms, payment
  institutions and crypto-asset service providers, and indirectly their ICT third-party providers.
- **Main areas** (as ESMA presents them):
  1. ICT risk management (governance, identification, protection, detection, response and recovery, backup policies).
  2. ICT third-party risk management (register of contractual arrangements, key contract provisions, exit strategies).
  3. Digital operational resilience testing (a testing programme; advanced threat-led penetration testing for some firms).
  4. ICT-related incidents (classification, and reporting of major incidents to the competent authority).
  5. Information sharing on cyber threats.
  6. Oversight of critical ICT third-party providers designated by the European Supervisory Authorities.
- **What it means for a backend team**:
  - Incidents must be detectable, classifiable and reportable quickly: good monitoring, clear severity criteria,
    timelines kept in the incident record. Reporting deadlines are set in the technical standards; check them.
  - Backup, restore and recovery must be defined and **tested** (RTO/RPO are not paper numbers).
  - A new SaaS or cloud dependency is an ICT third-party arrangement: it goes into the register and needs
    contractual and exit-strategy review. "Just add this API" can be a compliance event.
  - Resilience testing (including scenario-based and, for some firms, threat-led penetration testing) is expected.

## UK: operational resilience (FCA / PRA)

- **What**: the FCA and PRA operational resilience rules (FCA policy statement PS21/3 and the PRA equivalent).
- **Core ideas**: firms identify their **important business services** (those whose disruption could cause
  intolerable harm to consumers or markets), set **impact tolerances** (the maximum tolerable disruption), map the
  people, processes, technology and third parties behind each service, and test their ability to stay within
  tolerance under severe but plausible scenarios.
- **Timeline**: firms in scope had until **31 March 2025** to be able to operate their important business services
  within impact tolerances.
- **Engineering translation**: "Place and cancel an order" is very likely an important business service. Its
  impact tolerance (for example "customers cannot trade for more than N hours") drives RTO, architecture (multi-AZ,
  failover), runbooks and game days. Dependency mapping in the resilience README is exactly this mapping exercise.
- The UK also has a regime for critical third parties to the financial sector; check current FCA/PRA/Bank of England material.

## Card data: PCI DSS

- **When it applies**: if you store, process or transmit cardholder data (for example card top-ups to a trading
  account). Most brokers deliberately use a PSP's hosted fields or tokenisation so their own systems never see a
  full card number (PAN), which keeps their services out of PCI scope or shrinks it drastically.
- **Version**: the current standard is PCI DSS v4.x (v4.0.1 is the latest revision). v3.2.1 was retired on
  31 March 2024, and the "future-dated" requirements of v4.x became effective on **31 March 2025**.
- **Engineering translation**: never log a PAN; never put it in Kafka; if a service must handle one, it lives in a
  segmented cardholder data environment. The cleanest design is "we only ever hold the PSP's token".

## Payments: PSD2 and strong customer authentication (SCA)

- **What**: the second Payment Services Directive, Directive (EU) 2015/2366, and the regulatory technical standards
  on SCA and secure communication, Commission Delegated Regulation (EU) 2018/389.
- **SCA in one sentence**: authentication with at least two independent elements from different categories:
  knowledge (something only the user knows), possession (something only the user has) and inherence (something the
  user is). For remote electronic payments the authentication must also be **dynamically linked** to the amount
  and payee.
- **Relevance to a broker**: buying shares is an investment service (MiFID II), not a payment, but cash movements
  (withdrawals to a bank account, card or bank top-ups, adding a new payee account) are where PSD2 SCA typically
  appears, depending on the firm's licences and who acts as payment service provider. Treat "change the withdrawal
  bank account" as a high-risk action that deserves step-up authentication regardless.
- **What is coming**: PSD3 and a Payment Services Regulation (PSR). The European Parliament announced a provisional
  agreement with the Council in **November 2025**; it still needs formal adoption, and application dates come after
  that. Check the current status before mentioning specifics.

## Data protection: GDPR / UK GDPR

- **What**: Regulation (EU) 2016/679; in the UK, the UK GDPR with the Data Protection Act 2018.
- **Principles an engineer must apply**: data minimisation, purpose limitation, storage limitation (retention),
  integrity and confidentiality (security), data protection by design and by default, and accountability.
- **Breaches**: a personal data breach must generally be notified to the supervisory authority within 72 hours of
  becoming aware of it, unless it is unlikely to result in a risk to individuals. Engineering needs logs and audit
  trails good enough to answer "whose data, which fields, since when" quickly.
- **Right to erasure is not absolute**: it does not apply where processing is necessary to comply with a legal
  obligation. A broker must keep trade and transaction records for the regulatory retention period even if the
  customer asks for deletion; what it must delete is data it no longer has a basis to keep.

## Record-keeping: MiFID II

- **What**: Directive 2014/65/EU (MiFID II) and its delegated regulations.
- Firms must keep records of all services, activities and transactions sufficient for supervision.
- Records of communications relating to transactions (Article 16(7)) must be kept for **five years**, and up to
  **seven years** where the competent authority requests it. Other record-keeping rules set their own periods.
- **Engineering translation**: retention is per data category. Orders, executions and audit trails are kept for the
  regulatory period in append-only, tamper-evident storage, and are exactly the data GDPR erasure does not remove.

## Anti-money laundering (headline only)

Customer due diligence (KYC) data and transaction records are kept for a minimum period after the end of the
business relationship under the EU AML framework and national law (commonly five years; check the current EU AML
package and local rules). This is another legal-obligation basis that limits erasure.

## How to talk about this in an interview

- "I am not the compliance owner, but I design so that compliance is provable: tested recovery, incident data,
  audit trails, data inventories, and retention implemented in code."
- "Erasure versus immutable logs is solved by separating identity from records and by crypto-shredding, with
  regulatory retention as the documented exception."
- "Adding a third-party API to a trading flow is a DORA third-party-risk question before it is a coding task."
