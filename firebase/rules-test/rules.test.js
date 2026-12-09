// Security-rules tests for firebase/firestore.rules, against the local emulator.
//   cd firebase/rules-test && npm install && npm test
import { readFileSync } from "node:fs";
import { after, before, beforeEach, test } from "node:test";
import { assertFails, assertSucceeds, initializeTestEnvironment } from "@firebase/rules-unit-testing";
import { deleteDoc, doc, getDoc, getDocs, collection, serverTimestamp, setDoc, Timestamp, updateDoc, writeBatch } from "firebase/firestore";

let env;
const OWNER = "owner-uid";
const STRANGER = "stranger-uid";
const PC = "pc-uid";
const OTHER_PC = "other-pc-uid";

const google = (uid) => env.authenticatedContext(uid, { firebase: { sign_in_provider: "google.com" } }).firestore();
const anon = (uid) => env.authenticatedContext(uid, { firebase: { sign_in_provider: "anonymous" } }).firestore();

const list = (extra = {}) => ({
  schema: 1, name: "Shopping", accent: 0, createdAt: 1, daily: false, resetDay: 0, updatedAt: 1,
  order: [], orderUpdatedAt: 0, tasks: {}, deletedTasks: {}, serverUpdatedAt: serverTimestamp(), ...extra,
});
const offer = (pcUid, minutes = 10) => ({
  pcUid, deviceName: "DESKTOP-1", platform: "windows", createdAt: serverTimestamp(),
  expiresAt: Timestamp.fromMillis(Date.now() + minutes * 60_000),
});

async function link(code = "ABCDEFGH", pcUid = PC) {
  await assertSucceeds(setDoc(doc(anon(pcUid), "pairCodes", code), offer(pcUid)));
  const db = google(OWNER);
  const batch = writeBatch(db);
  batch.set(doc(db, "users", OWNER, "devices", pcUid), { name: "DESKTOP-1", platform: "windows", linkedAt: serverTimestamp() });
  batch.update(doc(db, "pairCodes", code), { ownerUid: OWNER, ownerName: "me@example.com", claimedAt: serverTimestamp() });
  return batch.commit();
}

before(async () => {
  env = await initializeTestEnvironment({
    projectId: "demo-todowidget",
    firestore: { rules: readFileSync(new URL("../firestore.rules", import.meta.url), "utf8") },
  });
});
beforeEach(() => env.clearFirestore());
after(() => env.cleanup());

test("the owner reads and writes their own lists, always server-stamped", async () => {
  const db = google(OWNER);
  await assertSucceeds(setDoc(doc(db, "users", OWNER, "lists", "L"), list()));
  await assertFails(setDoc(doc(db, "users", OWNER, "lists", "M"), list({ serverUpdatedAt: 5 })));
  await assertSucceeds(getDoc(doc(db, "users", OWNER, "lists", "L")));
  await assertSucceeds(setDoc(doc(db, "users", OWNER), { listOrder: ["L"], listOrderUpdatedAt: 1, serverUpdatedAt: serverTimestamp() }));
});

test("nobody else can touch an account", async () => {
  await assertSucceeds(setDoc(doc(google(OWNER), "users", OWNER, "lists", "L"), list()));
  await assertFails(getDoc(doc(google(STRANGER), "users", OWNER, "lists", "L")));
  await assertFails(getDoc(doc(anon(PC), "users", OWNER, "lists", "L")));
  await assertFails(setDoc(doc(anon(PC), "users", OWNER, "lists", "X"), list()));
  await assertFails(getDocs(collection(anon(PC), "users", OWNER, "lists")));
});

test("an anonymous PC cannot pose as an owner of its own space", async () => {
  await assertFails(setDoc(doc(anon(PC), "users", PC, "lists", "L"), list()));
  await assertFails(setDoc(doc(anon(PC), "users", PC, "devices", OTHER_PC), { name: "x", platform: "w", linkedAt: serverTimestamp() }));
});

test("pairing: the PC offers, the owner claims, and the PC is then let in", async () => {
  await assertSucceeds(link());
  const pc = anon(PC);
  await assertSucceeds(getDocs(collection(pc, "users", OWNER, "lists")));
  await assertSucceeds(setDoc(doc(pc, "users", OWNER, "lists", "P"), list({ name: "Made on PC" })));
  await assertSucceeds(updateDoc(doc(pc, "users", OWNER, "lists", "P"), "name", "Renamed", "serverUpdatedAt", serverTimestamp()));
  await assertSucceeds(getDoc(doc(pc, "users", OWNER, "devices", PC)));
  // A linked PC still cannot link others, nor read the list of devices, nor hard-delete a list.
  await assertFails(setDoc(doc(pc, "users", OWNER, "devices", OTHER_PC), { name: "x", platform: "w", linkedAt: serverTimestamp() }));
  await assertFails(getDocs(collection(pc, "users", OWNER, "devices")));
  await assertFails(deleteDoc(doc(pc, "users", OWNER, "lists", "P")));
  // The PC that offered the code can tidy it away.
  await assertSucceeds(deleteDoc(doc(pc, "pairCodes", "ABCDEFGH")));
});

test("removing the PC on the phone shuts it out at once", async () => {
  await link();
  await assertSucceeds(deleteDoc(doc(google(OWNER), "users", OWNER, "devices", PC)));
  await assertFails(getDocs(collection(anon(PC), "users", OWNER, "lists")));
});

test("a PC can disconnect itself", async () => {
  await link();
  await assertSucceeds(deleteDoc(doc(anon(PC), "users", OWNER, "devices", PC)));
});

test("codes cannot be listed, hijacked, self-claimed, reused or claimed late", async () => {
  await assertSucceeds(setDoc(doc(anon(PC), "pairCodes", "ABCDEFGH"), offer(PC)));
  await assertFails(getDocs(collection(google(STRANGER), "pairCodes")));
  // Another PC cannot overwrite the offer with its own id.
  await assertFails(setDoc(doc(anon(OTHER_PC), "pairCodes", "ABCDEFGH"), offer(OTHER_PC)));
  // Nor offer a code in someone else's name, nor one that lives too long.
  await assertFails(setDoc(doc(anon(OTHER_PC), "pairCodes", "HGFEDCBA"), offer(PC)));
  await assertFails(setDoc(doc(anon(OTHER_PC), "pairCodes", "HGFEDCBA"), offer(OTHER_PC, 60)));
  // An anonymous PC cannot claim a code.
  await assertFails(updateDoc(doc(anon(OTHER_PC), "pairCodes", "ABCDEFGH"), { ownerUid: OTHER_PC, ownerName: "x", claimedAt: serverTimestamp() }));
  // The owner claims it once; a second claim fails.
  await assertSucceeds(updateDoc(doc(google(OWNER), "pairCodes", "ABCDEFGH"), { ownerUid: OWNER, ownerName: "me", claimedAt: serverTimestamp() }));
  await assertFails(updateDoc(doc(google(STRANGER), "pairCodes", "ABCDEFGH"), { ownerUid: STRANGER, ownerName: "x", claimedAt: serverTimestamp() }));
  // Claiming in someone else's name, or changing the PC id, is refused.
  await assertSucceeds(setDoc(doc(anon(PC), "pairCodes", "JJJJKKKK"), offer(PC)));
  await assertFails(updateDoc(doc(google(OWNER), "pairCodes", "JJJJKKKK"), { ownerUid: STRANGER, ownerName: "x", claimedAt: serverTimestamp() }));
  await assertFails(updateDoc(doc(google(OWNER), "pairCodes", "JJJJKKKK"), { ownerUid: OWNER, pcUid: STRANGER }));
  // An expired code cannot be claimed.
  await assertSucceeds(setDoc(doc(anon(PC), "pairCodes", "EXPIRED2"), offer(PC, -1)));
  await assertFails(updateDoc(doc(google(OWNER), "pairCodes", "EXPIRED2"), { ownerUid: OWNER, ownerName: "me", claimedAt: serverTimestamp() }));
});

test("the owner can delete everything for account deletion", async () => {
  await link();
  const db = google(OWNER);
  await setDoc(doc(db, "users", OWNER, "lists", "L"), list());
  await setDoc(doc(db, "users", OWNER), { listOrder: [], listOrderUpdatedAt: 0, serverUpdatedAt: serverTimestamp() });
  await assertSucceeds(deleteDoc(doc(db, "users", OWNER, "lists", "L")));
  await assertSucceeds(deleteDoc(doc(db, "users", OWNER, "devices", PC)));
  await assertSucceeds(deleteDoc(doc(db, "users", OWNER)));
});
