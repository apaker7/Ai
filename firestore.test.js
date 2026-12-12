const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_nadi_123";
const BOB_UID = "bob_nadi_456";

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

test("Unauthenticated user: denied all reads and writes", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const now = new Date(Date.now() - 1000);

  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("chats").get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("memories").get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Anon",
      preferredLanguage: "EN",
      darkTheme: false,
      createdAt: now,
      updatedAt: now,
    })
  );
});

test("UserProfile: owner create & preference update succeed; cross-user & ghost fields fail", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 5000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Aiman Hakim",
      preferredLanguage: "BM",
      darkTheme: false,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Valid partial preference update
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      preferredLanguage: "MANGLISH",
      darkTheme: true,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Reject immutable createdAt mutation
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject ghost field (Shadow Update test)
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      isAdmin: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject cross-user read and write
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).update({
      displayName: "Hijacked",
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test("ChatSession & ChatMessage: Kotlin payloads, batch create, list queries, and bounds", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 10000);

  // Create ChatSession (matches NadiFirestoreRepository.createChat)
  const chatRef = aliceDb.collection("users").doc(ALICE_UID).collection("chats").doc("chat_01");
  await assertSucceeds(
    chatRef.set({
      userId: ALICE_UID,
      title: "SPM Add Maths Help",
      mode: "CHAT",
      lastMessagePreview: "",
      messageCount: 0,
      pinned: false,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Reject @DocumentId 'id' in payload
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("chats").doc("chat_bad").set({
      id: "chat_bad",
      userId: ALICE_UID,
      title: "Bad Chat",
      mode: "CHAT",
      lastMessagePreview: "",
      messageCount: 0,
      pinned: false,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Reject future timestamp
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("chats").doc("chat_future").set({
      userId: ALICE_UID,
      title: "Future Chat",
      mode: "CHAT",
      lastMessagePreview: "",
      messageCount: 0,
      pinned: false,
      createdAt: new Date(Date.now() + 60000),
      updatedAt: new Date(Date.now() + 60000),
    })
  );

  // Create ChatMessage with optional attachment fields omitted (matches Kotlin filterValues)
  const msg1Ref = chatRef.collection("messages").doc("msg_01");
  await assertSucceeds(
    msg1Ref.set({
      userId: ALICE_UID,
      chatId: "chat_01",
      role: "user",
      text: "Boleh terangkan quadratic formula dalam BM?",
      mode: "CHAT",
      hasGeneratedImage: false,
      createdAt: new Date(Date.now() - 2000),
    })
  );

  // Create ChatMessage with optional attachment fields populated
  const msg2Ref = chatRef.collection("messages").doc("msg_02");
  await assertSucceeds(
    msg2Ref.set({
      userId: ALICE_UID,
      chatId: "chat_01",
      role: "user",
      text: "Analyze this code file",
      mode: "FILE",
      attachmentName: "Main.kt",
      attachmentMime: "text/plain",
      hasGeneratedImage: false,
      createdAt: new Date(Date.now() - 1000),
    })
  );

  // Update chat activity metadata (matches NadiFirestoreRepository.addMessage)
  await assertSucceeds(
    chatRef.update({
      title: "Quadratic Formula in BM",
      mode: "CHAT",
      lastMessagePreview: "Analyze this code file",
      messageCount: 2,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Rename & pin chat
  await assertSucceeds(
    chatRef.update({
      title: "Pinned Study Chat",
      pinned: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // List queries (matches observeChats & observeMessages)
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("chats").orderBy("updatedAt", "desc").get()
  );
  await assertSucceeds(
    chatRef.collection("messages").orderBy("createdAt", "asc").get()
  );

  // Message updates are strictly immutable
  await assertFails(msg1Ref.update({ text: "Tampered" }));

  // Orphaned message pointing to non-existent chat fails existsAfter check
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("chats")
      .doc("nonexistent_chat")
      .collection("messages")
      .doc("msg_orphan")
      .set({
        userId: ALICE_UID,
        chatId: "nonexistent_chat",
        role: "user",
        text: "Orphan",
        mode: "CHAT",
        hasGeneratedImage: false,
        createdAt: new Date(Date.now() - 1000),
      })
  );

  // Cross-user isolation
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("chats").get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("chats").doc("chat_01").collection("messages").get()
  );
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("chats").doc("chat_01").delete());

  // Owner delete succeeds
  await assertSucceeds(msg1Ref.delete());
  await assertSucceeds(chatRef.delete());
});

test("UserMemory: owner CRUD & toggle succeed; cross-user & invalid category/length fail", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 5000);

  const memRef = aliceDb.collection("users").doc(ALICE_UID).collection("memories").doc("mem_01");
  await assertSucceeds(
    memRef.set({
      userId: ALICE_UID,
      fact: "Year 2 Computer Science student at UM learning Kotlin and Python",
      category: "STUDY",
      active: true,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Toggle active
  await assertSucceeds(
    memRef.update({
      active: false,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Edit fact & category
  await assertSucceeds(
    memRef.update({
      fact: "Prefers concise Manglish explanations with Kotlin code examples",
      category: "CODING",
      active: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject invalid category
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("memories").doc("mem_bad_cat").set({
      userId: ALICE_UID,
      fact: "Valid fact",
      category: "UNKNOWN_CATEGORY",
      active: true,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Reject oversized fact (>300 chars)
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("memories").doc("mem_long").set({
      userId: ALICE_UID,
      fact: "a".repeat(305),
      category: "GENERAL",
      active: true,
      createdAt: created,
      updatedAt: created,
    })
  );

  // List memories
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("memories").orderBy("createdAt", "desc").get()
  );

  // Cross-user isolation
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("memories").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("memories").doc("mem_01").delete());

  // Owner delete
  await assertSucceeds(memRef.delete());
});
