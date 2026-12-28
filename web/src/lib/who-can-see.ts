/**
 * Who can see a job's files (ADR 0035, ADR 0038): the one statement, for every place that says it. The website and the
 * docs show all of it (`{{who-can-see}}` in docs/site/); the renting form and the website's short notes show the line that
 * matters most before sending anything. The Terms say the third point in their own words. A stronger promise than these
 * isn't true: the laptop is the host's own.
 */
export const WHO_CAN_SEE = [
  {
    point: "The host isn't told who you are.",
    detail:
      "We never give them your name, your email or your account. If you message each other, they see your username.",
  },
  {
    point: "Our app doesn't show them your job.",
    detail:
      "None of its files, settings or logs. They see that a job ran, which service it was, how long it took, what it earned, and whether it could use the internet.",
  },
  {
    point: "Somebody with administrator rights on that laptop could still look.",
    detail: "The laptop is theirs, so they could look at a job, its files or its memory while it runs.",
  },
  {
    point: "The job's disk is encrypted, and erased when the job ends.",
    detail: "That protects against a look later, not against a look while it runs.",
  },
  {
    point: "So choose what you send.",
    detail:
      "No personal data and nothing confidential to a laptop you don't know. If a job needs a token, give it one that can only read, from Secrets, and revoke it afterwards.",
  },
] as const;

/** The same in one line, always in view before renting. */
export const BEFORE_YOU_SEND =
  "Somebody with administrator rights on the laptop could look at your job while it runs, so don't send anything confidential.";
