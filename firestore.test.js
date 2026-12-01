const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_uid_123";
const BOB_UID = "bob_uid_456";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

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

test("Unauthenticated user cannot read, list, or create sms_messages", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("sms_messages").where("userId", "==", ALICE_UID).get());
  await assertFails(
    unauthDb.collection("sms_messages").doc("msg_unauth").set({
      userId: ALICE_UID,
      message: "<#> Your code is 123456\nFA+9qCX9VSu",
      timestamp: new Date(Date.now() - 1000),
      receivedAt: "2026-12-01 01:05:00",
    })
  );
});

test("Authenticated owner can create, query, get, and delete own sms_messages", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const validPayload = {
    userId: ALICE_UID,
    message: "<#> Your verification code is 482910\nFA+9qCX9VSu",
    timestamp: new Date(Date.now() - 1000),
    receivedAt: "2026-12-01 01:05:00",
  };

  await assertSucceeds(
    aliceDb.collection("sms_messages").doc("msg_1").set(validPayload)
  );
  await assertSucceeds(
    aliceDb.collection("sms_messages").doc("msg_1").get()
  );
  await assertSucceeds(
    aliceDb.collection("sms_messages").where("userId", "==", ALICE_UID).get()
  );
  await assertSucceeds(
    aliceDb.collection("sms_messages").doc("msg_1").delete()
  );
});

test("Rejects extra ghost fields (including @DocumentId id), blank messages, and future timestamps", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();

  // Rejects extra `id` field
  await assertFails(
    aliceDb.collection("sms_messages").doc("msg_ghost").set({
      id: "msg_ghost",
      userId: ALICE_UID,
      message: "Test",
      timestamp: new Date(Date.now() - 1000),
      receivedAt: "2026-12-01 01:05:00",
    })
  );

  // Rejects empty message
  await assertFails(
    aliceDb.collection("sms_messages").doc("msg_empty").set({
      userId: ALICE_UID,
      message: "",
      timestamp: new Date(Date.now() - 1000),
      receivedAt: "2026-12-01 01:05:00",
    })
  );

  // Rejects tampered future timestamp
  await assertFails(
    aliceDb.collection("sms_messages").doc("msg_future").set({
      userId: ALICE_UID,
      message: "Future SMS",
      timestamp: new Date(Date.now() + 60000),
      receivedAt: "2026-12-01 01:05:00",
    })
  );
});

test("Blocks cross-user read, list, create spoofing, update, and delete", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("sms_messages").doc("bob_msg").set({
      userId: BOB_UID,
      message: "<#> Bob OTP 999111\nFA+9qCX9VSu",
      timestamp: new Date(Date.now() - 5000),
      receivedAt: "2026-12-01 01:04:55",
    });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();

  // Cannot read or delete Bob's doc
  await assertFails(aliceDb.collection("sms_messages").doc("bob_msg").get());
  await assertFails(aliceDb.collection("sms_messages").doc("bob_msg").delete());

  // Unfiltered list or querying Bob's userId must fail
  await assertFails(aliceDb.collection("sms_messages").get());
  await assertFails(
    aliceDb.collection("sms_messages").where("userId", "==", BOB_UID).get()
  );

  // Cannot spoof Bob's userId on create
  await assertFails(
    aliceDb.collection("sms_messages").doc("spoof_msg").set({
      userId: BOB_UID,
      message: "Spoofed SMS",
      timestamp: new Date(Date.now() - 1000),
      receivedAt: "2026-12-01 01:05:00",
    })
  );

  // Updates are disallowed (immutable SMS log)
  await assertFails(
    aliceDb.collection("sms_messages").doc("bob_msg").update({ message: "Tampered" })
  );
});
