# Seeded-fault experiment

This folder contains the seeded-fault experiment reported in the thesis (Chapter 7). It checks whether TeMDA
reports GDPR violations in realistic models, where many consents, contracts, requests and notifications
interact, and not only in the small test models of PrivacyDSLv3.

## What is done

The three case-study models (Green Bank `B`, City Hospital `H`, BISIS `L`) are valid: TeMDA reports no
violation in them. Every mutant makes one change to a fresh copy of one of them. The mutant is saved, loaded
again and validated with all OCL rules, as TeMDA does after an annotated operation. The names of the rules
that report a violation are recorded.

The fault types and the expected outcomes were written down on 8 December 2026, before the first run:

- **Group A**: GDPR violations that TeMDA is expected to report. Every mutant lists the rules expected to report it.
- **Group B**: GDPR violations outside what TeMDA checks (Table 7.1 of the thesis). They are expected not to be reported.
- **Group C**: changes that are not violations. Any report is a false alarm.
- **Group K**: controls. For mutants that add several objects, the correct counterpart is also validated and
  must produce no report. This checks that a reported violation is caused by the seeded fault and not by the
  way the mutant was built.

| Type | Group | GDPR article | Fault | Case studies |
| --- | --- | --- | --- | --- |
| 1 | A | 6 | Collection without any lawful basis | B, H, L |
| 2 | A | 6, 7 | Processing before the consent was given | B, H, L |
| 3 | A | 6 | Processing after the consent expired | B, H, L |
| 4 | A | 5(1)(b) | Processing for a purpose not specified at collection | B, H, L |
| 5 | A | 5(1)(b), 29 | Processing by someone outside the controller | B, H, L |
| 6 | A | 6(1)(c), (e) | Legal obligation or public interest without the legal act or court approval | B (2 mutants) |
| 7 | A | 7(3) | Processing after the consent was withdrawn | B |
| 8 | A | 17(1)(b) | Data not erased after the consent was withdrawn | B |
| 9 | A | 8 | Consent for a child given by the child | B, H |
| 10 | A | 9 | Health or genetic data on legitimate interests, without explicit consent | H, L |
| 11 | A | 9(2)(a) | Genetic data on implied consent | L |
| 12 | A | 14 | Data from a third party, data subject not informed | B |
| 13 | A | 13, 14 | Data subject informed only after the transfer to a third country | B |
| 14 | A | 16 | Rectification request never executed | B |
| 15 | A | 12(3) | Response after the time limit | B |
| 16 | A | 18(2) | Processing during the restriction | B |
| 17 | A | 18(3) | Restriction lifted without informing the data subject | B |
| 18 | A | 21(3) | Objection to direct marketing denied | B |
| 19 | A | 19 | Erasure without informing the recipients | B |
| 20 | A | 44–49 | Transfer to a third country without a ground | B, H |
| 21 | A | 28 | Processor without a contract | B, H, L |
| 22 | A | 5(1)(e) | Processing after the end of the storage period | B, H, L |
| 23 | B | 17(1)(b) | Erasure a year after the withdrawal | B |
| 24 | B | 14(3) | Data subject informed three months after the data were obtained | B |
| 25 | B | 12(4) | Request denied for a reason that has no basis | B |
| 26 | B | 12(3) | Time limit extended without informing the data subject | B |
| 27 | B | 6 | Marketing presented as a legal obligation | B, H, L |
| 28 | C |  | New processing with a valid basis | B, H, L |
| 29 | C |  | Processing moved within the validity of the consent | B, H, L |
| 30 | C |  | Additional notification that is not required | B, H, L |

The exact change made by every mutant is in `src/seeded/SeededFaults.java` and in the `change` column of the results.
An independent legal expert was asked to confirm, for every fault type, whether it is a GDPR violation.

## How to run

From the root of the TeMDA repository, in Git Bash on Windows or in a shell on Linux or macOS (JDK 21):

```
seeded/run-seeded.sh <path-to-PrivacyDSLv3> <path-to-bisisGDPRCompliance.xmi>
```

for example

```
seeded/run-seeded.sh ../PrivacyDSLv3 ../Bisis/bisis-backend/bisisGDPRCompliance.xmi
```

The script compiles PrivacyModel from the sources, so the results belong to the current rules.

## Results

Every run writes a folder `seeded/results/<date-time>/` with

- `results.csv`: one row per mutant with the expected rules, the reported rules, the outcome and the rules
  reported in addition to the expected ones,
- `summary.txt`: the outcomes per group and the list of unexpected outcomes,
- `mutants/`: every mutated model, so that each result can be inspected,
- copies of the three unchanged models.

Outcomes: `detected` (an expected rule reported the fault), `detected-other-rule`, `missed`,
`not-detected-as-expected` (group B), `no-alarm` and `false-alarm` (groups C and K).

## Pilot run

A pilot run was made before the final one. The controls showed two errors in how two mutants were built,
which were corrected before the final run: the new data source of mutant type 12 was not declared in the
configuration of the model, and the end of the storage period of mutant type 22 fell before the start of
the BISIS collection. No expected outcome was changed.

The experiment code was written with the help of an AI assistant (Claude, Anthropic) and reviewed by the author.
The results reported in the thesis were obtained by the author on her own computer.
