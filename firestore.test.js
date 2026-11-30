const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_upsc_123";
const BOB_UID = "bob_upsc_456";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function validNotePayload(uid, ts = new Date(Date.now() - 2000)) {
  return {
    userId: uid,
    title: "Basic Structure Doctrine",
    subject: "GS-II Polity",
    noteType: "SUMMARY",
    gist: "Parliament can amend the Constitution under Art. 368 but cannot alter its basic structure.",
    bulletPoints: [
      "Evolved in Kesavananda Bharati v. State of Kerala (1973).",
      "Judicial review, federalism, and secularism are core components.",
    ],
    prelimsFacts: ["13-judge bench delivered the 7:6 verdict."],
    mainsAngle: "Balances parliamentary sovereignty with constitutional supremacy.",
    mnemonic: "K-B-73: Keep Basics Intact.",
    sources: ["Constitution of India (Art. 368)", "M. Laxmikanth, Indian Polity"],
    pinned: false,
    createdAt: ts,
    updatedAt: ts,
  };
}

function validQuizAttemptPayload(uid, ts = new Date(Date.now() - 2000)) {
  return {
    userId: uid,
    topic: "Fundamental Rights & Writs",
    subject: "GS-II Polity",
    dateKey: "2026-11-28",
    totalQuestions: 10,
    correctCount: 7,
    wrongCount: 2,
    skippedCount: 1,
    accuracyPercent: 70,
    upscScore: 12.68,
    durationSeconds: 420,
    sourcesSummary: ["Constitution of India", "NCERT Class XI"],
    questions: [
      {
        question: "Which Article empowers the Supreme Court to issue writs?",
        options: ["Article 14", "Article 21", "Article 32", "Article 226"],
        correctIndex: 2,
        selectedIndex: 2,
        explanation: "Article 32 grants the right to constitutional remedies before the SC.",
        source: "Constitution of India, Article 32",
      },
    ],
    createdAt: ts,
    updatedAt: ts,
  };
}

function validStudyPlanPayload(uid, ts = new Date(Date.now() - 2000)) {
  return {
    userId: uid,
    title: "14-Day Polity & Economy Sprint",
    examStage: "PRELIMS",
    dailyHours: 6,
    durationDays: 14,
    focusSubjects: ["GS-II Polity", "GS-III Economy"],
    tasks: [
      {
        taskId: "day1_1",
        dayLabel: "Day 1",
        timeSlot: "06:30 - 08:30",
        subject: "GS-II Polity",
        topic: "Fundamental Rights & DPSPs",
        sourceBook: "M. Laxmikanth + NCERT Class XI",
        completed: false,
      },
      {
        taskId: "day1_2",
        dayLabel: "Day 1",
        timeSlot: "10:00 - 12:00",
        subject: "GS-III Economy",
        topic: "RBI Monetary Policy Tools",
        sourceBook: "RBI Annual Report + NCERT Macroeconomics",
        completed: false,
      },
    ],
    completedTaskCount: 0,
    totalTaskCount: 2,
    createdAt: ts,
    updatedAt: ts,
  };
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

// --- UNAUTHENTICATED ACCESS TESTS ---

test("Unauthenticated user: denied across all collections", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection(`users/${ALICE_UID}/revisionNotes`).get());
  await assertFails(unauthDb.collection(`users/${ALICE_UID}/quizAttempts`).get());
  await assertFails(unauthDb.collection(`users/${ALICE_UID}/studyPlans`).get());
  await assertFails(
    unauthDb
      .collection(`users/${ALICE_UID}/revisionNotes`)
      .doc("note_1")
      .set(validNotePayload(ALICE_UID))
  );
});

// --- REVISION NOTES TESTS ---

test("RevisionNotes: owner create, list, pin toggle, delete succeed; ghost field & cross-user fail", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const noteRef = aliceDb.collection(`users/${ALICE_UID}/revisionNotes`).doc("note_1");

  await assertSucceeds(noteRef.set(validNotePayload(ALICE_UID)));
  await assertSucceeds(aliceDb.collection(`users/${ALICE_UID}/revisionNotes`).get());

  // Partial pin update matching Kotlin repository
  await assertSucceeds(
    noteRef.update({
      pinned: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject immutable createdAt mutation
  await assertFails(
    noteRef.update({
      createdAt: new Date(Date.now() - 100),
      updatedAt: new Date(Date.now() - 100),
    })
  );

  // Reject shadow/ghost field injection & @DocumentId 'id' in create
  await assertFails(
    aliceDb
      .collection(`users/${ALICE_UID}/revisionNotes`)
      .doc("note_2")
      .set({ ...validNotePayload(ALICE_UID), id: "note_2" })
  );
  await assertFails(
    aliceDb
      .collection(`users/${ALICE_UID}/revisionNotes`)
      .doc("note_3")
      .set({ ...validNotePayload(ALICE_UID), isAdmin: true })
  );

  // Reject future timestamp
  await assertFails(
    aliceDb
      .collection(`users/${ALICE_UID}/revisionNotes`)
      .doc("note_4")
      .set(validNotePayload(ALICE_UID, new Date(Date.now() + 60000)))
  );

  // Cross-user read/write denied
  await assertFails(bobDb.collection(`users/${ALICE_UID}/revisionNotes`).doc("note_1").get());
  await assertFails(bobDb.collection(`users/${ALICE_UID}/revisionNotes`).get());
  await assertFails(
    bobDb.collection(`users/${ALICE_UID}/revisionNotes`).doc("note_1").update({
      pinned: false,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  await assertSucceeds(noteRef.delete());
});

// --- QUIZ ATTEMPTS TESTS ---

test("QuizAttempts: owner create & list succeed; update locked; cross-user & bad math fail", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const attemptRef = aliceDb.collection(`users/${ALICE_UID}/quizAttempts`).doc("attempt_1");

  await assertSucceeds(attemptRef.set(validQuizAttemptPayload(ALICE_UID)));
  await assertSucceeds(aliceDb.collection(`users/${ALICE_UID}/quizAttempts`).get());

  // Terminal state lock: updates must fail
  await assertFails(
    attemptRef.update({
      correctCount: 10,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject inconsistent count totals (correct + wrong + skipped != total)
  await assertFails(
    aliceDb
      .collection(`users/${ALICE_UID}/quizAttempts`)
      .doc("attempt_bad")
      .set({ ...validQuizAttemptPayload(ALICE_UID), correctCount: 9 })
  );

  // Reject invalid dateKey format
  await assertFails(
    aliceDb
      .collection(`users/${ALICE_UID}/quizAttempts`)
      .doc("attempt_bad_date")
      .set({ ...validQuizAttemptPayload(ALICE_UID), dateKey: "28-11-2026" })
  );

  // Cross-user access denied
  await assertFails(bobDb.collection(`users/${ALICE_UID}/quizAttempts`).doc("attempt_1").get());
  await assertFails(bobDb.collection(`users/${ALICE_UID}/quizAttempts`).get());

  await assertSucceeds(attemptRef.delete());
});

// --- STUDY PLANS TESTS ---

test("StudyPlans: owner create, task completion update, list succeed; bad counts & cross-user fail", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const planRef = aliceDb.collection(`users/${ALICE_UID}/studyPlans`).doc("plan_1");

  await assertSucceeds(planRef.set(validStudyPlanPayload(ALICE_UID)));
  await assertSucceeds(aliceDb.collection(`users/${ALICE_UID}/studyPlans`).get());

  // Partial update toggling first task completion
  const updatedTasks = validStudyPlanPayload(ALICE_UID).tasks;
  updatedTasks[0].completed = true;
  await assertSucceeds(
    planRef.update({
      tasks: updatedTasks,
      completedTaskCount: 1,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject completedTaskCount exceeding totalTaskCount
  await assertFails(
    planRef.update({
      tasks: updatedTasks,
      completedTaskCount: 5,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject invalid examStage enum
  await assertFails(
    aliceDb
      .collection(`users/${ALICE_UID}/studyPlans`)
      .doc("plan_bad")
      .set({ ...validStudyPlanPayload(ALICE_UID), examStage: "INTERVIEW_ONLY" })
  );

  // Cross-user denied
  await assertFails(bobDb.collection(`users/${ALICE_UID}/studyPlans`).doc("plan_1").get());
  await assertSucceeds(planRef.delete());
});
