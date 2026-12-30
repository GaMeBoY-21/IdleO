# India's data protection rules, one by one

The Digital Personal Data Protection Rules, 2025 (G.S.R. 846(E), dated 13 November 2025), against what we have. Read on 30 December 2026 from a [copy of the English Gazette pages](https://du991dnb5pm56.cloudfront.net/documents/dpdpa/DPDP_Rules_2025_English_only.pdf): MeitY's own site refused the fetch, and the corrigendum of December 2025 (G.S.R. 892(E), reported as typing errors only) wasn't read. LEGAL(confirm) for every line.

**When.** Rules 1, 2 and 17 to 21 (the Board) since November 2025. Rule 4 (consent managers) since November 2026. **Rules 3, 5 to 16, 22 and 23 eighteen months after publication: 13 May 2027** (some sources count from the 14th; plan for the 13th).

| Rule | What it asks | What we have | What's missing | Who |
| --- | --- | --- | --- | --- |
| 3. Notice | A notice that stands on its own: each kind of data, each purpose, and links to withdraw consent (as easily as it was given), use one's rights and complain to the Board | The privacy notice lists the data and why item by item, how to see, correct, delete, withdraw and complain, and the grievance officer | It names the account pages but doesn't link them or the Board. One tick agrees to the Terms and the notice together. Withdrawing is "write to us" or deleting the account | Lawyer: the words, whether one tick will do. Us: add the links with the approved text |
| 4. Consent managers | Registration and duties of consent managers | We aren't one | Whether we must take consent given through one (Act section 6(7)) | Lawyer |
| 5, 12, 16. State use, exemptions, research | Nothing of a private service like this one | | | |
| 6. Security safeguards | (a) encryption or masking, (b) access control, (c) logs and review that show unauthorised access, (d) backups, (e) keep those logs and the personal data a year, (f) the duty in each processor's contract, (g) measures that make it all stick | TLS everywhere, sealed messages and job secrets, k3s Secrets and the AWS server's disk encrypted, admin masking; roles, second factor, network policies; the chained audit log with its off-site copy, the security log, who looked at whose data; WAL every 30 seconds and a monthly restore | (e): server logs are kept 180 days and Grafana Cloud's 14. (f): no processor's terms have been checked and recorded. A DigitalOcean server's disk encryption isn't confirmed | Lawyer: does (e) ask a year of our logs (then `KEEP_DAYS`, the notice and the disk change). Product owner: accept and file each processor's data processing terms |
| 7. Breaches | Tell each affected person without delay: what, how far, when, likely consequences, what we did, what they can do, whom to ask. Tell the Board at once, and in full within 72 hours | breach.md: the steps, notices by email and in the app from the admin console, the Board's report as a template, and now where it happened, its likely impact, what led to it and who caused it | Someone on duty who can be reached, and the Board's way of filing | Product owner; lawyer |
| 8(1)–(2). Erasure after inactivity | Large shops, social networks and games (Third Schedule: 2 crore users, or 50 lakh for games) erase after 3 years idle, with 48 hours' warning | | Not us | |
| **8(3). Keep a year** | Keep personal data, traffic data and logs of processing **at least one year**, for the State's purposes in the Seventh Schedule, then erase | Money and admin records (8 years), the security log (a year) | **We delete much sooner, and the notice promises to:** checkpoints 7 days, results 30, what a job used and when a machine was online 90, server logs 180, Grafana 14, a deleted message's words 30, a deleted account after 7 days. Nothing is changed: keeping more is the opposite of what people are told today | **Lawyer, first question** |
| 9. Whom to ask | A contact for data questions, on the site and in every answer to a rights request | The grievance officer on Contact and Privacy; every privacy or grievance reply, deletion email and export message now ends with their name and email | A real name, address and postal address in production (`LEGAL_GRIEVANCE_*`; it won't start without them) | Product owner |
| 10. Children | A parent's verifiable consent before any processing of an under-18's data | 18 and over only: the box is required (`NoticeTests`) | Nothing checks the answer | Lawyer: is the person's own word enough |
| 11. Guardians | Check a lawful guardian's appointment when consent comes from one | Nothing | Whether an adult-only service needs a way for guardians | Lawyer |
| 13. Significant data fiduciaries | Yearly assessment and audit, some data kept in India | | Not notified as one | |
| 14. Rights and grievances | Publish how to ask and with what identifier; answer grievances within 90 days at most; let a person nominate someone | Account pages, or writing from the account's email; acknowledged at once, resolved within 15 days, with a due date and an alert (`SupportTests`); nomination by writing to the grievance officer | Nothing | |
| 15. Data abroad | Allowed, unless the government orders otherwise | The notice names who may process outside India | Watch for an order | Product owner |
| 22. Appeals | How to appeal the Board's orders | | Ours to use, nothing to build | |
| 23. Government requests | Give the government what it lawfully asks, without telling the person when it says so | Nothing written | Who receives such a request, checks it's genuine and answers | Product owner and lawyer |

The Act starts some duties of its own with the rules. One the rules don't repeat: the notice and the consent request must be offered in English or any Eighth Schedule language (sections 5(3) and 6(3), not re-read with the rules). Our legal texts are English only. Lawyer and product owner.

## Questions for the lawyer

1. Rule 8(3) and rule 6(1)(e): which of our short-lived records must be kept a year, and does that include an account someone asked us to delete?
2. Is one tick for the Terms and the privacy notice a valid consent request (Act section 6, rule 3)?
3. Is "I'm 18 or older" enough for rule 10?
4. Must we accept consent through a consent manager, and serve guardians (rule 11)?
5. Which languages must the notice be offered in at launch?
6. Who may lawfully ask for data under rule 23, and how do we check it's them?
