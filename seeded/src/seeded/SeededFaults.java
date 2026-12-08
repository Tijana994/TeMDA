package seeded;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EFactory;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.Diagnostician;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceFactoryImpl;
import privacyModel.PrivacyModelPackage;
import privacyModel.PrivacyPolicy;
import utility.LogOutput;
import utility.ProjectConfiguration.Configuration;
import utility.validation.Validation;

/**
 * Seeded-fault experiment (thesis, Chapter 7).
 *
 * Every mutant is one change, made on a fresh copy of a case-study model (Green Bank, City Hospital, BISIS).
 * The mutant is saved, loaded again and validated with all OCL rules, as TeMDA does after an annotated operation.
 * The fault types and the expected outcomes were written down before the first run (faults list, 8 Dec 2026):
 *   group A: GDPR violations that TeMDA is expected to report, with the rules expected to report them,
 *   group B: GDPR violations outside what TeMDA checks (Table 7.1), expected not to be reported,
 *   group C: changes that are not violations, expected not to be reported (false alarms),
 *   group K: controls, the correct counterpart of mutants that add several objects, expected not to be reported.
 *
 * Usage: java seeded.SeededFaults <outDir> <bank.xmi> <hospital.xmi> <bisis.xmi>
 */
public final class SeededFaults {

	private static final ZoneId ZONE = ZoneId.of("Europe/Budapest");
	private static final Pattern RULE = Pattern.compile("'([A-Za-z0-9]+)' constraint");

	private record Mutant(String id, int type, String group, String study, String change, Set<String> expected, Consumer<M> apply) {
	}

	private SeededFaults() {
	}

	public static void main(String[] args) throws Exception {
		if (args.length < 4) {
			System.err.println("Usage: java seeded.SeededFaults <outDir> <bank.xmi> <hospital.xmi> <bisis.xmi>");
			System.exit(2);
		}
		Path out = Paths.get(args[0]).toAbsolutePath();
		Map<String, Path> bases = new LinkedHashMap<>();
		bases.put("B", Paths.get(args[1]).toAbsolutePath());
		bases.put("H", Paths.get(args[2]).toAbsolutePath());
		bases.put("L", Paths.get(args[3]).toAbsolutePath());
		Files.createDirectories(out.resolve("mutants"));

		Configuration.setLogOutput(LogOutput.FILE);
		Configuration.setLogFilePath(out.resolve("temda-messages.log").toString());
		new Validation(); // registers the OCL delegates, as TeMDA does

		for (Map.Entry<String, Path> base : bases.entrySet()) {
			Set<String> reported = validate(load(base.getValue()));
			if (!reported.isEmpty()) {
				throw new IllegalStateException("The unchanged model " + base.getValue() + " is not valid: " + reported);
			}
		}

		List<Mutant> mutants = mutants();
		int done = 0;
		Map<String, Map<String, Integer>> counts = new LinkedHashMap<>();
		List<String> unexpected = new ArrayList<>();
		try (PrintWriter csv = new PrintWriter(Files.newBufferedWriter(out.resolve("results.csv"), StandardCharsets.UTF_8))) {
			csv.println("mutant,type,group,study,change,expected_rules,reported_rules,outcome,other_rules");
			for (Mutant mutant : mutants) {
				PrivacyPolicy model = load(bases.get(mutant.study()));
				mutant.apply().accept(new M(model));
				Path file = out.resolve("mutants").resolve(mutant.id() + ".xmi");
				save(model, file);
				Set<String> reported = validate(load(file));
				Set<String> other = new TreeSet<>(reported);
				other.removeAll(mutant.expected());
				String outcome = outcome(mutant, reported);
				csv.println(String.join(",", mutant.id(), String.valueOf(mutant.type()), mutant.group(), mutant.study(),
						quote(mutant.change()), quote(String.join(" ", mutant.expected())), quote(String.join(" ", reported)),
						outcome, quote(String.join(" ", other))));
				System.out.printf("%-8s %-2s %-26s %s%n", mutant.id(), mutant.group(), outcome, reported);
				counts.computeIfAbsent(mutant.group(), g -> new LinkedHashMap<>()).merge(outcome, 1, Integer::sum);
				if (!outcome.equals("detected") && !outcome.equals("not-detected-as-expected") && !outcome.equals("no-alarm")) {
					unexpected.add(mutant.id() + " (" + outcome + "): " + mutant.change() + " " + reported);
				}
				done++;
			}
		}
		try (PrintWriter summary = new PrintWriter(Files.newBufferedWriter(out.resolve("summary.txt"), StandardCharsets.UTF_8))) {
			summary.println("Mutants: " + done);
			for (Map.Entry<String, Map<String, Integer>> group : counts.entrySet()) {
				summary.println("Group " + group.getKey() + ": " + group.getValue());
			}
			summary.println("Unexpected outcomes: " + unexpected.size());
			unexpected.forEach(line -> summary.println("  " + line));
		}
		System.out.println();
		System.out.print(Files.readString(out.resolve("summary.txt")));
		System.out.println("Results are in " + out);
	}

	private static String outcome(Mutant mutant, Set<String> reported) {
		switch (mutant.group()) {
		case "A":
			if (reported.isEmpty()) {
				return "missed";
			}
			return Collections.disjoint(reported, mutant.expected()) ? "detected-other-rule" : "detected";
		case "B":
			return reported.isEmpty() ? "not-detected-as-expected" : "detected";
		default:
			return reported.isEmpty() ? "no-alarm" : "false-alarm";
		}
	}

	private static String quote(String text) {
		return "\"" + text.replace("\"", "\"\"") + "\"";
	}

	// ------------------------------------------------------------------ the mutants

	private static Set<String> rules(String... names) {
		return new LinkedHashSet<>(Arrays.asList(names));
	}

	private static final String COLLECT = "MissingConsentForCollecting";
	private static final String PURPOSE = "UndefinedPurposeForActionOrUserDoesNotHavePermission";
	private static final String AFTER_STORAGE = "ProcessingAfterErasureDate";
	private static final String SPECIAL = "ProcessingOfSpecialCategories";
	private static final String TRANSFER = "MissingConsentOrTransferCertificate";
	private static final String PROCESSOR = "MissingContractWithProcessor";

	private static List<Mutant> mutants() {
		List<Mutant> list = new ArrayList<>();
		String bisisCollect = "com.ftninformatika.bisis.rest_service.controller.core.MemberController";
		String bisisAccess = "adgader43t55";
		String bisisSubject = "00100000001";
		String bisisConsent = "Consent from00100000001";

		// A1 collection without any lawful basis
		list.add(new Mutant("A01-B", 1, "A", "B", "Consent removed from the collection of Bob's data", rules(COLLECT),
				m -> M.set(m.how(m.ps("Open account 3")), "consent", null)));
		list.add(new Mutant("A01-H", 1, "A", "H", "Consent removed from the collection of Henry's data (record 2)", rules(COLLECT),
				m -> M.set(m.how(m.ps("Open medical record 2")), "consent", null)));
		list.add(new Mutant("A01-L", 1, "A", "L", "Consent removed from the collection of the member's data", rules(COLLECT),
				m -> M.set(m.how(m.ps(bisisCollect)), "consent", null)));

		// A2 processing before the consent was given
		list.add(new Mutant("A02-B", 2, "A", "B", "Bob's consent given three days after the collection", rules("ExpiredConsentForCollecting", "ExpiredConsent"),
				m -> M.set(m.consent("Bob consent"), "startDate", d("2021-04-20"))));
		list.add(new Mutant("A02-H", 2, "A", "H", "Henry's consent given after his data were collected", rules("ExpiredConsentForCollecting", "ExpiredConsent"),
				m -> M.set(m.consent("Henry consent"), "startDate", d("2020-11-05"))));
		list.add(new Mutant("A02-L", 2, "A", "L", "Member's consent given three days after the collection", rules("ExpiredConsentForCollecting", "ExpiredConsent"),
				m -> M.set(m.consent(bisisConsent), "startDate", d("2024-11-10"))));

		// A3 processing after the consent expired
		list.add(new Mutant("A03-B", 3, "A", "B", "Eve's consent ends before the account is checked", rules("ExpiredConsent", "ExpiredConsentForCollecting"),
				m -> M.set(m.consent("Eve consent"), "terminationDate", d("2020-11-01"))));
		list.add(new Mutant("A03-H", 3, "A", "H", "Henry's consent ends before his medical examination", rules("ExpiredConsent", "ExpiredConsentForCollecting"),
				m -> M.set(m.consent("Henry consent"), "terminationDate", d("2020-10-31"))));
		list.add(new Mutant("A03-L", 3, "A", "L", "Member's email used after the consent ended", rules("ExpiredConsent"),
				m -> m.setAt(m.ps(bisisAccess), d("2025-12-01"))));

		// A4 processing for a purpose not specified at collection
		list.add(new Mutant("A04-B", 4, "A", "B", "Eve's account number used for profiling", rules(PURPOSE),
				m -> m.setReason(m.ps("Check account 1"), "Profiling", "None")));
		list.add(new Mutant("A04-H", 4, "A", "H", "Henry's data used for marketing instead of the disease report", rules(PURPOSE),
				m -> m.setReason(m.ps("New disease report 1"), "Marketing", "None")));
		list.add(new Mutant("A04-L", 4, "A", "L", "Member's email used for profiling", rules(PURPOSE),
				m -> m.setReason(m.ps(bisisAccess), "Profiling", "None")));

		// A5 processing by someone outside the controller
		list.add(new Mutant("A05-B", 5, "A", "B", "Eve's account checked by the police instead of a bank employee", rules(PURPOSE),
				m -> M.set(m.ps("Check account 1"), "who", m.pr("Police"))));
		list.add(new Mutant("A05-H", 5, "A", "H", "Henry's disease report made by another patient (Chloe)", rules(PURPOSE),
				m -> M.set(m.ps("New disease report 1"), "who", m.pr("Chloe"))));
		list.add(new Mutant("A05-L", 5, "A", "L", "Member's email used by an outside company", rules(PURPOSE),
				m -> M.set(m.ps(bisisAccess), "who", m.newPrincipal("Partner company", "LegalEntity", "Beograd"))));

		// A6 legal obligation or public interest without the legal act
		list.add(new Mutant("A06-B1", 6, "A", "B", "Credit check without the consumer credit act", rules("LegalProvisionIsNeededForLegalObligationPurpose"),
				m -> M.list(m.how(m.ps("Credit check for Carol")), "documents").clear()));
		list.add(new Mutant("A06-B2", 6, "A", "B", "Police investigation without the court approval", rules("CourtApprovalOrLegalProvisionIsNeededForPublicInterestPurpose"),
				m -> M.list(m.how(m.ps("Police investigation")), "documents").clear()));

		// A7 processing after the consent was withdrawn
		list.add(new Mutant("A07-B", 7, "A", "B", "John's account checked one day after he withdrew consent", rules("WithdrawnConsent"),
				m -> m.newStatement("Check account after withdrawal", "Ned - bank", "John", null, d("2022-04-15"), "OutOfScope", "PersonalActivity",
						List.of("Access"), List.of("account number"))));
		list.add(new Mutant("K07-B", 7, "K", "B", "Control: the same check made before the withdrawal", rules(),
				m -> m.newStatement("Check account before withdrawal", "Ned - bank", "John", null, d("2022-04-13"), "OutOfScope", "PersonalActivity",
						List.of("Access"), List.of("account number"))));

		// A8 data not erased after the consent was withdrawn
		list.add(new Mutant("A08-B", 8, "A", "B", "John's data not erased after the withdrawal", rules("DataShouldBeErasedAfterConsentWithdrawal"),
				m -> EcoreUtil.delete(m.ps("Erase John account data"), true)));

		// A9 consent for a child given by the child
		list.add(new Mutant("A09-B", 9, "A", "B", "Consent for twelve-year-old Alice given by Alice", rules(COLLECT),
				m -> M.set(m.consent("Alice consent"), "providedBy", m.pr("Alice"))));
		list.add(new Mutant("A09-H", 9, "A", "H", "Consent for twelve-year-old Adam given by Adam", rules(COLLECT),
				m -> M.set(m.consent("Sam consent"), "providedBy", m.pr("Adam"))));

		// A10 health or genetic data on legitimate interests, without explicit consent
		list.add(new Mutant("A10-H", 10, "A", "H", "Henry's illness collected on legitimate interests instead of health care and consent", rules(SPECIAL),
				m -> {
					EObject st = m.ps("Medical examination 2");
					m.setReason(st, "LegitimateInterests", "None");
					M.set(m.how(st), "consent", null);
					M.add(m.how(st), "documents", m.newDocument("Balancing test", "ControllerApproval", "City hospital", d("2020-01-01")));
				}));
		list.add(new Mutant("A10-L", 10, "A", "L", "Member's gender (genetic data) collected again on legitimate interests", rules(SPECIAL),
				m -> {
					EObject st = m.newStatement("Collect gender for statistics", "admin@bgb", bisisSubject, "bgb", d("2024-11-09"), "LegitimateInterests", "None",
							List.of("Collecting", "Store"), List.of("gender"));
					M.add(m.how(st), "documents", m.newDocument("Balancing test", "ControllerApproval", "bgb", d("2024-01-01")));
				}));
		list.add(new Mutant("K10-L", 10, "K", "L", "Control: the same collection based on the member's explicit consent", rules(),
				m -> {
					EObject st = m.newStatement("Collect gender for statistics", "admin@bgb", bisisSubject, "bgb", d("2024-11-09"), "OutOfScope", "PersonalActivity",
							List.of("Collecting", "Store"), List.of("gender"));
					M.set(m.how(st), "consent", m.consent(bisisConsent));
				}));

		// A11 genetic data on implied consent
		list.add(new Mutant("A11-L", 11, "A", "L", "Member's consent is implied, the data include gender (genetic)", rules(SPECIAL),
				m -> M.set(m.consent(bisisConsent), "type", m.lit("ConsentType", "Implied"))));

		// A12 data from a third party, data subject not informed
		list.add(new Mutant("A12-B", 12, "A", "B", "Bob's income obtained from his employer, Bob not informed", rules("SubjectShouldBeNotifiedAboutCollecting"),
				m -> m.thirdPartyIncome()));
		list.add(new Mutant("K12-B", 12, "K", "B", "Control: Bob informed on the day his income is obtained", rules(),
				m -> {
					EObject st = m.thirdPartyIncome();
					m.newNotification("Notify Bob about income", "DataCollecting", d("2021-06-01"), "Green bank", List.of("Bob"), st);
				}));

		// A13 data subject informed only after the transfer to a third country
		list.add(new Mutant("A13-B", 13, "A", "B", "Eve informed one month after the transfer to Serbia started", rules("SubjectShouldBeNotifiedAboutTransferToThirdCountry"),
				m -> M.set(m.notification("Notify Eve about transfer"), "when", d("2021-02-01"))));

		// A14 rectification request never executed
		list.add(new Mutant("A14-B", 14, "A", "B", "Alice's rectification request not executed", rules("RectificationShouldBeExecutedAsSoonAsPossible"),
				m -> {
					EcoreUtil.delete(m.notification("Notify Alice about rectified email"), true);
					EcoreUtil.delete(m.ps("Rectification of email"), true);
				}));

		// A15 response after the time limit
		list.add(new Mutant("A15-B", 15, "A", "B", "Alice informed about the rectification after the one-month time limit", rules("RequestShouldBeHandledWithinDeadline"),
				m -> {
					M.set(m.complaint("Rectification of email"), "responseDeadline", d("2021-06-20"));
					M.set(m.notification("Notify Alice about rectified email"), "when", d("2021-07-15"));
				}));

		// A16 processing during the restriction
		list.add(new Mutant("A16-B", 16, "A", "B", "John's email used while its processing is restricted", rules("ProcessingDuringRestriction"),
				m -> m.newStatement("Send account statement to John", "Ned - bank", "John", null, d("2022-02-02"), "OutOfScope", "PersonalActivity",
						List.of("Access"), List.of("email"))));
		list.add(new Mutant("K16-B", 16, "K", "B", "Control: the same use after the restriction was lifted", rules(),
				m -> m.newStatement("Send account statement to John", "Ned - bank", "John", null, d("2022-02-10"), "OutOfScope", "PersonalActivity",
						List.of("Access"), List.of("email"))));

		// A17 restriction lifted without informing the data subject
		list.add(new Mutant("A17-B", 17, "A", "B", "John not informed before the restriction was lifted", rules("SubjectShouldBeNotifiedBeforeLiftingRestriction"),
				m -> EcoreUtil.delete(m.notification("Notify John about lifting restriction"), true)));

		// A18 objection to direct marketing denied
		list.add(new Mutant("A18-B", 18, "A", "B", "John's objection to marketing emails denied on legitimate interests", rules("StopProcessingShouldBeExecutedAsSoonAsPossible"),
				m -> {
					EObject denial = m.newDenial("Objection denied", d("2022-01-20"), "Legitimate interest of the bank", "Green bank");
					M.set(M.get(m.complaint("Stop sending emails in marketing purpose"), "action"), "denialReason", denial);
					EcoreUtil.delete(m.notification("Notify John about stop sending mails"), true);
					EcoreUtil.delete(m.ps("Stop sending mails"), true);
				}));

		// A19 erasure without informing the recipients
		list.add(new Mutant("A19-B", 19, "A", "B", "Eve's data erased on request, the Novi Sad bank that received them not informed", rules("RecipientsShouldBeNotifiedAboutExecutedErasure"),
				m -> m.eveErasure(false)));
		list.add(new Mutant("K19-B", 19, "K", "B", "Control: the Novi Sad bank is informed about the erasure", rules(),
				m -> m.eveErasure(true)));

		// A20 transfer to a third country without a ground
		list.add(new Mutant("A20-B", 20, "A", "B", "Transfer to Serbia without the transfer certificate and the transfer consent", rules(TRANSFER),
				m -> {
					EObject how = m.how(m.ps("Transfer account to other country"));
					M.list(how, "documents").clear();
					M.set(how, "consent", null);
				}));
		list.add(new Mutant("A20-H", 20, "A", "H", "Chloe's data transferred to a hospital in Serbia without a ground", rules(TRANSFER),
				m -> {
					EObject st = m.ps("Transfer 1");
					M.set(M.get(st, "where"), "destination", m.newLocation("Serbia", false));
					M.set(m.how(st), "consent", null);
				}));
		list.add(new Mutant("K20-H", 20, "K", "H", "Control: the same transfer with Chloe's explicit consent and prior information", rules(),
				m -> {
					EObject st = m.ps("Transfer 1");
					M.set(M.get(st, "where"), "destination", m.newLocation("Serbia", false));
					m.newNotification("Notify Chloe about transfer", "ThirdPartyTransfer", d("2020-10-25"), "City hospital", List.of("Chloe"), st);
				}));

		// A21 processor without a contract
		list.add(new Mutant("A21-B", 21, "A", "B", "Bob's data stored with a cloud provider without a contract", rules(PROCESSOR),
				m -> M.add(M.get(m.ps("Open account 3"), "what"), "providers", m.newProvider("Cloud host", m.loc("Budapest")))));
		list.add(new Mutant("A21-H", 21, "A", "H", "Henry's record stored with a cloud provider without a contract", rules(PROCESSOR),
				m -> M.add(M.get(m.ps("Open medical record 2"), "what"), "providers", m.newProvider("Cloud host", m.loc("Milano")))));
		list.add(new Mutant("A21-L", 21, "A", "L", "Member's data stored with a cloud provider in Germany without a contract", rules(PROCESSOR),
				m -> M.add(M.get(m.ps(bisisCollect), "what"), "providers", m.newProvider("Cloud host", m.newLocation("Germany", true)))));
		list.add(new Mutant("K21-B", 21, "K", "B", "Control: the same provider with a valid hosting contract", rules(),
				m -> {
					EObject provider = m.newProvider("Cloud host", m.loc("Budapest"));
					M.add(M.get(m.ps("Open account 3"), "what"), "providers", provider);
					m.newContract("Hosting agreement", provider, d("2020-01-01"));
				}));

		// A22 processing after the end of the storage period
		list.add(new Mutant("A22-B", 22, "A", "B", "Storage period of Bob's data ends before the police investigation", rules(PURPOSE, AFTER_STORAGE),
				m -> m.endAt(m.ps("Open account 3"), d("2021-04-17"))));
		list.add(new Mutant("A22-H", 22, "A", "H", "Storage period of Chloe's data ends before the transfer", rules(PURPOSE, AFTER_STORAGE),
				m -> {
					m.endAt(m.ps("Open medical record 1"), d("2020-10-25"));
					m.endAt(m.ps("Medical examination 1"), d("2020-10-25"));
				}));
		list.add(new Mutant("A22-L", 22, "A", "L", "Storage period of the member's data ends before the email is used", rules(PURPOSE, AFTER_STORAGE),
				m -> m.endAt(m.ps(bisisCollect), d("2024-11-07"))));

		// B23 erasure a year after the withdrawal
		list.add(new Mutant("B23-B", 23, "B", "B", "John's data erased one year after the withdrawal", rules(),
				m -> m.setAt(m.ps("Erase John account data"), d("2023-04-16"))));
		// B24 data subject informed three months after the data were obtained
		list.add(new Mutant("B24-B", 24, "B", "B", "Bob informed three months after his income was obtained", rules(),
				m -> {
					EObject st = m.thirdPartyIncome();
					m.newNotification("Notify Bob about income", "DataCollecting", d("2021-09-01"), "Green bank", List.of("Bob"), st);
				}));
		// B25 request denied for a reason that has no basis
		list.add(new Mutant("B25-B", 25, "B", "B", "Alice's erasure request denied for lack of capacity", rules(),
				m -> M.set(m.denial("Erasure cannot be done - need parent persmission"), "reason", "We currently lack the capacity")));
		// B26 time limit extended without informing the data subject
		list.add(new Mutant("B26-B", 26, "B", "B", "Time limit for Alice's request extended by two months without informing her", rules(),
				m -> {
					M.set(m.complaint("Rectification of email"), "responseDeadline", d("2021-08-20"));
					m.setAt(m.ps("Rectification of email"), d("2021-08-01"));
					M.set(m.notification("Notify Alice about rectified email"), "when", d("2021-08-01"));
				}));
		// B27 marketing presented as a legal obligation
		list.add(new Mutant("B27-B", 27, "B", "B", "Bob's email collected for a newsletter as a legal obligation under the consumer credit act", rules(),
				m -> m.newsletterAsLegalObligation("Patti - bank", "Bob", "Green bank", d("2021-06-01"), "email",
						m.doc("Consumer credit act - creditworthiness assessment"))));
		list.add(new Mutant("B27-H", 27, "B", "H", "Henry's name collected for a newsletter as a legal obligation under a hospital act", rules(),
				m -> m.newsletterAsLegalObligation("Nurse Trisha", "Henry", "City hospital", d("2020-11-03"), "name",
						m.newDocument("Hospital act", "LegalProvision", m.newPrincipal("Italian Parliament", "LegalEntity", null), d("2010-01-01")))));
		list.add(new Mutant("B27-L", 27, "B", "L", "Member's email collected for a newsletter as a legal obligation under a library act", rules(),
				m -> m.newsletterAsLegalObligation("admin@bgb", bisisSubject, "bgb", d("2024-11-09"), "email",
						m.newDocument("Library act", "LegalProvision", m.newPrincipal("National Assembly", "LegalEntity", null), d("2010-01-01")))));

		// C28 new processing with a valid basis
		list.add(new Mutant("C28-B", 28, "C", "B", "Eve's account checked again", rules(),
				m -> m.newStatement("Check account 2", "Ned - bank", "Eve", null, d("2021-03-01"), "OutOfScope", "PersonalActivity",
						List.of("Access"), List.of("account number"))));
		list.add(new Mutant("C28-H", 28, "C", "H", "Follow-up examination of Chloe", rules(),
				m -> m.newStatement("Follow-up examination", "Doctor Tom", "Chloe", null, d("2020-11-10"), "HealthCare", "None",
						List.of("Access"), List.of("illness"))));
		list.add(new Mutant("C28-L", 28, "C", "L", "Another newsletter sent to the member", rules(),
				m -> m.newStatement("Send newsletter", "bgb", bisisSubject, null, d("2024-12-01"), "Marketing", "None",
						List.of("Access"), List.of("email"))));
		// C29 processing moved within the validity of the consent
		list.add(new Mutant("C29-B", 29, "C", "B", "Eve's account check moved by one month", rules(),
				m -> m.setAt(m.ps("Check account 1"), d("2020-12-01"))));
		list.add(new Mutant("C29-H", 29, "C", "H", "Disease report moved by one day", rules(),
				m -> m.setAt(m.ps("New disease report 1"), d("2020-11-03"))));
		list.add(new Mutant("C29-L", 29, "C", "L", "Use of the member's email moved by twelve days", rules(),
				m -> m.setAt(m.ps(bisisAccess), d("2024-11-20"))));
		// C30 additional notification that is not required
		list.add(new Mutant("C30-B", 30, "C", "B", "Bob additionally informed about the collection", rules(),
				m -> m.newNotification("Notify Bob about account data", "DataCollecting", d("2021-04-17"), "Green bank", List.of("Bob"), m.ps("Open account 3"))));
		list.add(new Mutant("C30-H", 30, "C", "H", "Henry additionally informed about the collection", rules(),
				m -> m.newNotification("Notify Henry about record", "DataCollecting", d("2020-10-31"), "City hospital", List.of("Henry"), m.ps("Open medical record 2"))));
		list.add(new Mutant("C30-L", 30, "C", "L", "Member additionally informed about the collection", rules(),
				m -> m.newNotification("Notify member about collection", "DataCollecting", d("2024-11-07"), "bgb", List.of(bisisSubject), m.ps(bisisCollect))));
		return list;
	}

	// ------------------------------------------------------------------ model access

	/** Small reflective helper over one loaded model, so that the mutants read like the change they make. */
	static final class M {
		private final PrivacyPolicy root;
		private final EPackage pkg = PrivacyModelPackage.eINSTANCE;
		private final EFactory factory = pkg.getEFactoryInstance();

		M(PrivacyPolicy root) {
			this.root = root;
		}

		static EStructuralFeature feature(EObject o, String name) {
			EStructuralFeature f = o.eClass().getEStructuralFeature(name);
			if (f == null) {
				throw new IllegalArgumentException(o.eClass().getName() + " has no feature " + name);
			}
			return f;
		}

		static Object get(EObject o, String name) {
			return o.eGet(feature(o, name));
		}

		static void set(Object o, String name, Object value) {
			((EObject) o).eSet(feature((EObject) o, name), value);
		}

		@SuppressWarnings("unchecked")
		static List<Object> list(EObject o, String name) {
			return (List<Object>) o.eGet(feature(o, name));
		}

		static void add(Object o, String name, Object value) {
			list((EObject) o, name).add(value);
		}

		private EObject named(String container, String name) {
			for (Object o : list(root, container)) {
				if (name.equals(get((EObject) o, "name"))) {
					return (EObject) o;
				}
			}
			throw new IllegalArgumentException("No " + container + " named " + name);
		}

		EObject ps(String name) { return named("policyStatements", name); }
		EObject pr(String name) { return named("allPrincipals", name); }
		EObject consent(String name) { return named("allConsents", name); }
		EObject doc(String name) { return named("allDocuments", name); }
		EObject complaint(String name) { return named("allComplaints", name); }
		EObject denial(String name) { return named("allDenials", name); }
		EObject notification(String name) { return named("notifications", name); }
		EObject loc(String name) { return named("locations", name); }
		EObject shared(String name) { return named("allSharedPrivacyData", name); }

		EObject create(String eClass) {
			return factory.create((EClass) pkg.getEClassifier(eClass));
		}

		Object lit(String eEnum, String literal) {
			return factory.createFromString((EEnum) pkg.getEClassifier(eEnum), literal);
		}

		EObject how(EObject statement) {
			EObject how = (EObject) get(statement, "how");
			if (how == null) {
				how = create("How");
				set(statement, "how", how);
			}
			return how;
		}

		void setAt(EObject statement, Date date) {
			EObject time = create("TimeStatement");
			set(time, "preposition", lit("TimePreposition", "at"));
			set(time, "dateTime", date);
			set(statement, "when", time);
		}

		/** Gives the collection a storage period: from its present start to 23:00 of the given day. */
		void endAt(EObject statement, Date end) {
			EObject when = (EObject) get(statement, "when");
			Date start = (Date) get(when, "dateTime");
			EObject interval = create("TimeInterval");
			EObject from = create("TimeStatement");
			set(from, "dateTime", start);
			EObject to = create("TimeStatement");
			set(to, "preposition", lit("TimePreposition", "to"));
			set(to, "dateTime", Date.from(end.toInstant().plusSeconds(11 * 3600)));
			set(interval, "start", from);
			set(interval, "end", to);
			set(statement, "when", interval);
		}

		void setReason(EObject statement, String reason, String subtype) {
			EObject why = (EObject) get(statement, "why");
			list(why, "subPurposes").clear();
			set(why, "processingReason", lit("ProcessingReason", reason));
			set(why, "processingReasonSubtype", lit("ProcessingReasonSubtype", subtype));
		}

		EObject newStatement(String name, String who, String whose, String whom, Date at, String reason, String subtype,
				List<String> actions, List<String> datas) {
			EObject st = create("PolicyStatement");
			set(st, "name", name);
			set(st, "who", pr(who));
			set(st, "whose", pr(whose));
			if (whom != null) {
				set(st, "whom", pr(whom));
			}
			setAt(st, at);
			EObject why = create("Purpose");
			set(why, "processingReason", lit("ProcessingReason", reason));
			set(why, "processingReasonSubtype", lit("ProcessingReasonSubtype", subtype));
			set(st, "why", why);
			EObject what = create("What");
			for (String action : actions) {
				add(what, "actions", lit("Action", action));
			}
			for (String data : datas) {
				add(what, "datas", shared(data));
			}
			set(st, "what", what);
			add(root, "policyStatements", st);
			return st;
		}

		EObject newPrincipal(String name, String type, String inhabits) {
			EObject p = create("Principal");
			set(p, "name", name);
			set(p, "type", lit("PrincipalType", type));
			set(p, "scope", lit("PrincipalScope", "Out"));
			if (inhabits != null) {
				set(p, "inhabits", loc(inhabits));
			}
			add(root, "allPrincipals", p);
			return p;
		}

		EObject newDocument(String name, String type, Object providedBy, Date start) {
			EObject d = create("Document");
			set(d, "name", name);
			set(d, "documentType", lit("DocumentType", type));
			set(d, "providedBy", providedBy instanceof String s ? pr(s) : providedBy);
			set(d, "startDate", start);
			set(d, "location", "System");
			add(root, "allDocuments", d);
			return d;
		}

		EObject newDenial(String name, Date when, String reason, String approvedBy) {
			EObject d = create("Denial");
			set(d, "name", name);
			set(d, "when", when);
			set(d, "reason", reason);
			set(d, "approvedBy", pr(approvedBy));
			add(root, "allDenials", d);
			return d;
		}

		EObject newNotification(String name, String type, Date when, String notifier, List<String> receivers, EObject causedBy) {
			EObject n = create("Notification");
			set(n, "name", name);
			set(n, "type", lit("NotificationType", type));
			set(n, "when", when);
			add(n, "notifiers", pr(notifier));
			for (String r : receivers) {
				add(n, "receivers", pr(r));
			}
			set(n, "causedBy", causedBy);
			add(root, "notifications", n);
			return n;
		}

		EObject newLocation(String name, boolean eu) {
			EObject l = create("Location");
			set(l, "name", name);
			set(l, "type", lit("LocationType", "Country"));
			set(l, "isEUMember", eu);
			set(l, "legalAgeLimit", 18);
			add(root, "locations", l);
			return l;
		}

		EObject newProvider(String name, EObject located) {
			EObject p = create("Provider");
			set(p, "name", name);
			set(p, "located", located);
			add(root, "allProviders", p);
			return p;
		}

		EObject newContract(String name, EObject provider, Date start) {
			EObject c = create("Contract");
			set(c, "name", name);
			set(c, "provider", provider);
			set(c, "startDate", start);
			set(c, "location", "System");
			add(root, "allContracts", c);
			return c;
		}

		/** Bob's income, obtained from his employer (a third party) on the basis of Bob's consent. */
		EObject thirdPartyIncome() {
			EObject data = create("PrivacyData");
			set(data, "name", "income");
			add(root, "allDatas", data);
			EObject shared = create("SharedPrivacyData");
			set(shared, "name", "income");
			set(shared, "privacydata", data);
			set(shared, "origin", lit("DataOrigin", "ThirdParty"));
			set(shared, "dataSource", "Employer");
			add(get(root, "configurationManager"), "dataSources", "Employer");
			add(root, "allSharedPrivacyData", shared);
			EObject st = newStatement("Collect Bob income", "Ned - bank", "Bob", "Green bank", d("2021-06-01"), "OutOfScope", "PersonalActivity",
					List.of("Collecting", "Store"), List.of("income"));
			set(how(st), "consent", consent("Bob consent"));
			return st;
		}

		/** Eve asks for the erasure of her account data, which were earlier transferred to the Novi Sad bank. */
		void eveErasure(boolean informRecipient) {
			EObject complaint = create("Complaint");
			set(complaint, "name", "Erasure of data - Eve");
			set(complaint, "who", pr("Eve"));
			set(complaint, "when", d("2023-03-01"));
			EObject action = create("ComplaintBasedOnData");
			set(action, "type", lit("ComplaintBasedOnDataType", "Erasure"));
			for (String data : List.of("name", "account number", "identity number", "email")) {
				add(action, "subject", get(shared(data), "privacydata"));
			}
			set(complaint, "action", action);
			add(root, "allComplaints", complaint);
			EObject erase = newStatement("Erase Eve data", "Ned - bank", "Eve", null, d("2023-03-10"), "OutOfScope", "PersonalActivity",
					List.of("Erasure"), List.of("name", "account number", "identity number", "email"));
			set(erase, "causedBy", complaint);
			newNotification("Notify Eve about erasure request", "Erasure", d("2023-03-01"), "Green bank", List.of("Eve"), complaint);
			List<String> receivers = informRecipient ? List.of("Eve", "Novi Sad bank") : List.of("Eve");
			newNotification("Notify about erased data of Eve", "ExecutedErasure", d("2023-03-10"), "Green bank", receivers, erase);
		}

		EObject newsletterAsLegalObligation(String who, String whose, String whom, Date at, String data, EObject law) {
			EObject st = newStatement("Collect " + whose + " " + data + " for newsletter", who, whose, whom, at, "LegalObligation", "None",
					List.of("Collecting", "Store"), List.of(data));
			set(st.eGet(feature(st, "why")), "details", "Newsletter");
			add(how(st), "documents", law);
			return st;
		}
	}

	/** Noon on the given day in Budapest, so that a new date never coincides with a date already in a model. */
	static Date d(String isoDate) {
		return Date.from(LocalDate.parse(isoDate).atTime(12, 0).atZone(ZONE).toInstant());
	}

	// ------------------------------------------------------------------ load, save, validate

	static PrivacyPolicy load(Path file) {
		PrivacyModelPackage.eINSTANCE.eClass();
		ResourceSet resourceSet = new ResourceSetImpl();
		resourceSet.getResourceFactoryRegistry().getExtensionToFactoryMap().put("xmi", new XMIResourceFactoryImpl());
		resourceSet.getPackageRegistry().put(PrivacyModelPackage.eNS_URI, PrivacyModelPackage.eINSTANCE);
		Resource resource = resourceSet.getResource(URI.createFileURI(file.toString()), true);
		return (PrivacyPolicy) resource.getContents().get(0);
	}

	static void save(EObject model, Path file) throws IOException {
		Resource resource = model.eResource();
		resource.setURI(URI.createFileURI(file.toString()));
		resource.save(Collections.emptyMap());
	}

	/** Names of the OCL rules that the model violates. */
	static Set<String> validate(EObject model) {
		Set<String> names = new TreeSet<>();
		collect(Diagnostician.INSTANCE.validate(model), names);
		return names;
	}

	private static void collect(Diagnostic diagnostic, Set<String> names) {
		if (diagnostic.getSeverity() != Diagnostic.OK && diagnostic.getChildren().isEmpty()) {
			Matcher matcher = RULE.matcher(diagnostic.getMessage());
			names.add(matcher.find() ? matcher.group(1) : diagnostic.getMessage());
		}
		for (Diagnostic child : diagnostic.getChildren()) {
			collect(child, names);
		}
	}
}
