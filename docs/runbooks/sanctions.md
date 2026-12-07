# A sanctions match

Someone we pay has a name that's on the OFAC, UN or EU sanctions list (ADR 0066). Their payouts and any new laptop wait until you decide. Nothing else happens to them: most matches are another person with the same name.

It's in the inbox as "Name on the … list", and due within two days, because someone's money is waiting.

## Decide

1. Open **Trust and safety → Sanctions**. The row has the list, its own reference (such as `CDi.001`) and the name as listed.
2. Look the reference up on the publisher's site: [OFAC](https://sanctionssearch.ofac.treas.gov/), the [UN](https://main.un.org/securitycouncil/en/content/un-sc-consolidated-list) or the [EU](https://data.europa.eu/data/datasets/consolidated-list-of-persons-groups-and-entities-subject-to-eu-financial-sanctions). It gives a birth date, places and sometimes a passport.
3. Compare them with what the account says. If you need more, ask the person through a ticket. Don't say why: ask them to confirm their date of birth.
4. **Someone else** lets their payouts go on, and that entry isn't raised for them again. Write how you know.
5. **It's them** keeps their payouts held. Stop there, tell the Owner, and take legal advice before paying, refunding or writing to them.

## The lists aren't being read

Each list is read once a day from its publisher, without an account. If one can't be read, the last one stays in use and it's tried again every hour; `OutsideListsStale` is in the digest once that has gone on for twelve hours. The control plane's log says which list and why. The addresses are `markets.sanctions.*` in application.yaml: check whether the publisher moved the file.
