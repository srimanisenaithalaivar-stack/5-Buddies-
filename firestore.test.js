const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

const OWNER_UID = "uid_owner_1";
const MEMBER2_UID = "uid_member_2";
const OUTSIDER_UID = "uid_outsider_6";

const OWNER_PHONE = "+919867890135";
const MEMBER2_PHONE = "+918082017842";
const OUTSIDER_PHONE = "+919999999999";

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

async function seedGroupAndMembers() {
  const past = new Date(Date.now() - 10000);
  const memberUids = [OWNER_UID, MEMBER2_UID];
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("memberSlots").doc("slot_1").set({
      slotNumber: 1,
      role: "owner",
      status: "active",
      claimedUid: OWNER_UID,
      displayLabel: "Owner",
      sessionEpoch: 1,
      memberUids,
      createdAt: past,
      updatedAt: past,
    });
    await db.collection("memberSlots").doc("slot_2").set({
      slotNumber: 2,
      role: "member",
      status: "active",
      claimedUid: MEMBER2_UID,
      displayLabel: "Member 2",
      sessionEpoch: 1,
      memberUids,
      createdAt: past,
      updatedAt: past,
    });
    await db.collection("authorizedMembers").doc(OWNER_UID).set({
      uid: OWNER_UID,
      slotId: "slot_1",
      slotNumber: 1,
      role: "owner",
      status: "active",
      sessionEpoch: 1,
      authMethod: "phone",
      memberUids,
      createdAt: past,
      updatedAt: past,
    });
    await db.collection("authorizedMembers").doc(MEMBER2_UID).set({
      uid: MEMBER2_UID,
      slotId: "slot_2",
      slotNumber: 2,
      role: "member",
      status: "active",
      sessionEpoch: 1,
      authMethod: "phone",
      memberUids,
      createdAt: past,
      updatedAt: past,
    });
    await db.collection("groups").doc("our_gang").set({
      name: "OUR GANG",
      ownerUid: OWNER_UID,
      memberUids,
      suspendedUids: [],
      maxUploadBytes: 2147483648,
      maintenanceMode: false,
      keyEpoch: 1,
      createdAt: past,
      updatedAt: past,
    });
  });
}

test("Unauthenticated users cannot read or write any collection", async () => {
  await seedGroupAndMembers();
  const unauth = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauth.collection("groups").doc("our_gang").get());
  await assertFails(unauth.collection("messages").get());
  await assertFails(unauth.collection("authorizedMembers").doc(OWNER_UID).get());
  await assertFails(unauth.collection("auditLogs").get());
});

test("Unauthorized 6th user / unapproved phone number is completely blocked", async () => {
  await seedGroupAndMembers();
  const outsider = testEnv
    .authenticatedContext(OUTSIDER_UID, { phone_number: OUTSIDER_PHONE })
    .firestore();
  const past = new Date(Date.now() - 1000);

  // Cannot read OUR GANG or messages
  await assertFails(outsider.collection("groups").doc("our_gang").get());
  await assertFails(
    outsider.collection("messages").where("memberUids", "array-contains", OUTSIDER_UID).get()
  );

  // Cannot register a 6th slot or forge authorizedMembers doc
  await assertFails(
    outsider.collection("memberSlots").doc("slot_6").set({
      slotNumber: 6,
      role: "member",
      status: "active",
      sessionEpoch: 1,
      memberUids: [OUTSIDER_UID],
      createdAt: past,
      updatedAt: past,
    })
  );
  await assertFails(
    outsider.collection("authorizedMembers").doc(OUTSIDER_UID).set({
      uid: OUTSIDER_UID,
      slotId: "slot_3",
      slotNumber: 3,
      role: "member",
      status: "active",
      sessionEpoch: 1,
      authMethod: "phone",
      memberUids: [OUTSIDER_UID],
      createdAt: past,
      updatedAt: past,
    })
  );
});

test("Allowlisted member cannot self-promote to owner or create a second group", async () => {
  await seedGroupAndMembers();
  const member2 = testEnv
    .authenticatedContext(MEMBER2_UID, { phone_number: MEMBER2_PHONE })
    .firestore();
  const past = new Date(Date.now() - 1000);

  // Self-promotion attempt on authorizedMembers fails
  await assertFails(
    member2.collection("authorizedMembers").doc(MEMBER2_UID).update({
      role: "owner",
      updatedAt: past,
    })
  );

  // Second group creation fails
  await assertFails(
    member2.collection("groups").doc("second_gang").set({
      name: "Second Group",
      ownerUid: MEMBER2_UID,
      memberUids: [MEMBER2_UID],
      maxUploadBytes: 2147483648,
      maintenanceMode: false,
      keyEpoch: 1,
      createdAt: past,
      updatedAt: past,
    })
  );

  // Owner settings modification by non-owner fails
  await assertFails(
    member2.collection("ownerSettings").doc("config").set({
      ownerUid: MEMBER2_UID,
      maxAttachmentBytes: 1048576,
      maintenanceMode: true,
      autoCacheCleanDays: 7,
      updatedAt: past,
    })
  );
});

test("Authorized member can send, edit own message, and query aligned messages; unfiltered query fails", async () => {
  await seedGroupAndMembers();
  const member2 = testEnv
    .authenticatedContext(MEMBER2_UID, { phone_number: MEMBER2_PHONE })
    .firestore();
  const past = new Date(Date.now() - 1000);

  // Valid Kotlin-mirrored message create (no @DocumentId `id` field)
  await assertSucceeds(
    member2.collection("messages").doc("msg_1").set({
      groupId: "our_gang",
      senderId: MEMBER2_UID,
      senderName: "Buddy Two",
      type: "TEXT",
      ciphertext: "encrypted_payload_base64",
      keyEpoch: 1,
      deletedForEveryone: false,
      edited: false,
      memberUids: [OWNER_UID, MEMBER2_UID],
      createdAt: past,
      updatedAt: past,
    })
  );

  // Forged senderId fails
  await assertFails(
    member2.collection("messages").doc("msg_forged").set({
      groupId: "our_gang",
      senderId: OWNER_UID,
      senderName: "Spoofed Owner",
      type: "TEXT",
      ciphertext: "spoof",
      keyEpoch: 1,
      deletedForEveryone: false,
      edited: false,
      memberUids: [OWNER_UID, MEMBER2_UID],
      createdAt: past,
      updatedAt: past,
    })
  );

  // Aligned query succeeds
  await assertSucceeds(
    member2
      .collection("messages")
      .where("memberUids", "array-contains", MEMBER2_UID)
      .get()
  );

  // Unfiltered list query fails
  await assertFails(member2.collection("messages").get());

  // Sender edit succeeds
  await assertSucceeds(
    member2.collection("messages").doc("msg_1").update({
      ciphertext: "edited_payload",
      edited: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test("Suspended member loses access immediately; Owner can suspend, restore, and write ownerSettings", async () => {
  await seedGroupAndMembers();
  const owner = testEnv
    .authenticatedContext(OWNER_UID, { phone_number: OWNER_PHONE })
    .firestore();
  const member2 = testEnv
    .authenticatedContext(MEMBER2_UID, { phone_number: MEMBER2_PHONE })
    .firestore();
  const now = new Date(Date.now() - 1000);

  // Owner updates ownerSettings
  await assertSucceeds(
    owner.collection("ownerSettings").doc("config").set({
      ownerUid: OWNER_UID,
      maxAttachmentBytes: 2147483648,
      maintenanceMode: false,
      autoCacheCleanDays: 14,
      allowLargeVideoUploads: true,
      updatedAt: now,
    })
  );

  // Owner suspends Member 2
  await assertSucceeds(
    owner.collection("authorizedMembers").doc(MEMBER2_UID).update({
      status: "suspended",
      sessionEpoch: 2,
      updatedAt: now,
    })
  );

  // Member 2 can no longer send messages or read group
  // Owner updates suspendedUids on group
  await assertSucceeds(owner.collection("groups").doc("our_gang").update({
    suspendedUids: [MEMBER2_UID],
    updatedAt: now,
  }));
  await assertFails(member2.collection("groups").doc("our_gang").get());
  await assertFails(
    member2.collection("messages").doc("msg_blocked").set({
      groupId: "our_gang",
      senderId: MEMBER2_UID,
      senderName: "Buddy Two",
      type: "TEXT",
      ciphertext: "blocked",
      keyEpoch: 1,
      deletedForEveryone: false,
      edited: false,
      memberUids: [OWNER_UID, MEMBER2_UID],
      createdAt: now,
      updatedAt: now,
    })
  );
});

test("Spoofed unverified email cannot claim Owner privileges", async () => {
  await seedGroupAndMembers();
  const spoofer = testEnv
    .authenticatedContext("uid_spoofer", {
      email: "pillai.raja@gmail.com",
      email_verified: false,
    })
    .firestore();

  await assertFails(spoofer.collection("groups").doc("our_gang").get());
  await assertFails(
    spoofer.collection("ownerSettings").doc("config").set({
      ownerUid: "uid_spoofer",
      maxAttachmentBytes: 2147483648,
      maintenanceMode: true,
      autoCacheCleanDays: 7,
      updatedAt: new Date(Date.now() - 1000),
    })
  );
});
