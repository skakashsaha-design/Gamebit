const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const DATABASE_ID = "ai-studio-android-chesshub-7c80fd1a-15f9-41cb-85ee-b807153588f0";
const ALICE_UID = "alice_chess_01";
const BOB_UID = "bob_chess_02";
const CHARLIE_UID = "charlie_chess_03";
const ADMIN_UID = "admin_mod_99";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function pastTs(offsetMs = 1500) {
  return new Date(Date.now() - offsetMs);
}

function futureTs(offsetMs = 60000) {
  return new Date(Date.now() + offsetMs);
}

function aliceProfilePayload(ts = pastTs()) {
  return {
    userId: ALICE_UID,
    username: "AliceGM",
    bio: "",
    countryIso: "BD",
    fideFederation: "BAN",
    bulletRating: 1500,
    blitzRating: 1500,
    rapidRating: 1500,
    classicalRating: 1500,
    puzzleRating: 1200,
    gamesPlayed: 0,
    wins: 0,
    draws: 0,
    losses: 0,
    studyCount: 0,
    achievementsCount: 0,
    onlineStatus: "online",
    publicVisible: true,
    createdAt: ts,
    updatedAt: ts,
  };
}

function initialGamePayload(whiteUid, blackUid, ts = pastTs()) {
  return {
    whiteUid,
    blackUid,
    whiteName: "AliceGM",
    blackName: "BobIM",
    participantUids: [whiteUid, blackUid],
    variant: "STANDARD",
    timeControl: "5+3",
    initialTimeMs: 300000,
    incrementMs: 3000,
    delayMs: 0,
    ratedGame: true,
    status: "active",
    fen: "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1",
    pgn: "",
    lastMoveUci: "",
    moveCount: 0,
    turn: "w",
    whiteTimeMs: 300000,
    blackTimeMs: 300000,
    whiteConnected: true,
    blackConnected: true,
    drawOfferBy: "",
    takebackOfferBy: "",
    result: "",
    resultReason: "",
    winnerUid: "",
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

function dbFor(ctx) {
  return ctx.firestore(DATABASE_ID);
}

test("Unauthenticated users cannot read or write any collection", async () => {
  const unauth = dbFor(testEnv.unauthenticatedContext());
  await assertFails(unauth.collection("public_profiles").where("publicVisible", "==", true).get());
  await assertFails(unauth.collection("games").where("status", "==", "active").get());
  await assertFails(unauth.collection("users").doc(ALICE_UID).get());
  await assertFails(unauth.collection("public_profiles").doc(ALICE_UID).set(aliceProfilePayload()));
});

test("Private users & rating_history: owner-only isolation, future timestamp & extra field rejection", async () => {
  const aliceDb = dbFor(testEnv.authenticatedContext(ALICE_UID));
  const bobDb = dbFor(testEnv.authenticatedContext(BOB_UID));
  const ts = pastTs();

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      email: "alice@example.com",
      displayName: "AliceGM",
      countryIso: "BD",
      fideFederation: "BAN",
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // Reject extra `id` field (@DocumentId guard) and future timestamp
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      displayName: "Alice2",
      updatedAt: futureTs(),
    })
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).get()
  );
  await assertFails(
    bobDb.collection("users").get()
  );

  // Owner partial update matching ensureUserInitialized
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      displayName: "Alice Updated",
      countryIso: "US",
      fideFederation: "USA",
      updatedAt: pastTs(100),
    })
  );

  // Rating history subcollection: create & owner list query (even when empty / populated)
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("rating_history")
      .orderBy("createdAt", "desc").limit(40).get()
  );
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("rating_history").doc("rh_1").set({
      timeCategory: "blitz",
      rating: 1516,
      delta: 16,
      gameId: "game_001",
      createdAt: pastTs(500),
    })
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("rating_history").get()
  );
});

test("Public profiles: zero-PII create, leaderboard query, identity/presence/rating updates, cross-user block", async () => {
  const aliceDb = dbFor(testEnv.authenticatedContext(ALICE_UID));
  const bobDb = dbFor(testEnv.authenticatedContext(BOB_UID));
  const ts = pastTs();

  // Cannot create profile with inflated ratings
  const inflated = aliceProfilePayload(ts);
  inflated.blitzRating = 2900;
  await assertFails(aliceDb.collection("public_profiles").doc(ALICE_UID).set(inflated));

  // Valid create
  await assertSucceeds(aliceDb.collection("public_profiles").doc(ALICE_UID).set(aliceProfilePayload(ts)));

  // Leaderboard query matches FirestoreOnlineChessRepository
  await assertSucceeds(
    bobDb.collection("public_profiles").where("publicVisible", "==", true).limit(50).get()
  );
  // Unfiltered query must fail
  await assertFails(bobDb.collection("public_profiles").get());

  // Cross-user update fails
  await assertFails(
    bobDb.collection("public_profiles").doc(ALICE_UID).update({
      username: "Hacked",
      updatedAt: pastTs(100),
    })
  );

  // Owner identity update & presence update succeed
  await assertSucceeds(
    aliceDb.collection("public_profiles").doc(ALICE_UID).update({
      username: "Alice_IM",
      bio: "Sicilian Najdorf player",
      countryIso: "BD",
      fideFederation: "BAN",
      publicVisible: true,
      updatedAt: pastTs(200),
    })
  );
  await assertSucceeds(
    aliceDb.collection("public_profiles").doc(ALICE_UID).update({
      onlineStatus: "in_game",
      updatedAt: pastTs(100),
    })
  );

  // Post-game rating update (one game played increment) succeeds; skipping gamesPlayed fails
  await assertSucceeds(
    aliceDb.collection("public_profiles").doc(ALICE_UID).update({
      blitzRating: 1516,
      gamesPlayed: 1,
      wins: 1,
      draws: 0,
      losses: 0,
      updatedAt: pastTs(50),
    })
  );
  await assertFails(
    aliceDb.collection("public_profiles").doc(ALICE_UID).update({
      blitzRating: 2400,
      gamesPlayed: 1,
      wins: 2,
      draws: 0,
      losses: 0,
      updatedAt: pastTs(10),
    })
  );
});

test("Matchmaking tickets & atomic batch match creation + cancellation guard", async () => {
  const aliceDb = dbFor(testEnv.authenticatedContext(ALICE_UID));
  const bobDb = dbFor(testEnv.authenticatedContext(BOB_UID));
  const ts = pastTs();

  await assertSucceeds(
    aliceDb.collection("match_tickets").doc("ticket_1").set({
      userId: ALICE_UID,
      username: "AliceGM",
      rating: 1500,
      variant: "STANDARD",
      timeControl: "5+3",
      ratedGame: true,
      minRating: 1100,
      maxRating: 1900,
      status: "waiting",
      matchedGameId: "",
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // Waiting queue query succeeds
  await assertSucceeds(
    bobDb.collection("match_tickets").where("status", "==", "waiting").limit(25).get()
  );

  // Bob CANNOT mark Alice's ticket matched without creating the backing /games doc in batch
  await assertFails(
    bobDb.collection("match_tickets").doc("ticket_1").update({
      status: "matched",
      matchedGameId: "fake_game_id",
      updatedAt: pastTs(200),
    })
  );

  // Bob matches Alice via atomic batch creating game_match_1 and marking ticket matched
  const batch = bobDb.batch();
  batch.set(bobDb.collection("games").doc("game_match_1"), initialGamePayload(ALICE_UID, BOB_UID, pastTs(150)));
  batch.update(bobDb.collection("match_tickets").doc("ticket_1"), {
    status: "matched",
    matchedGameId: "game_match_1",
    updatedAt: pastTs(150),
  });
  await assertSucceeds(batch.commit());

  // Terminal ticket cannot be reopened or cancelled once matched
  await assertFails(
    aliceDb.collection("match_tickets").doc("ticket_1").update({
      status: "cancelled",
      updatedAt: pastTs(10),
    })
  );
});

test("Games & Game Chat: turn enforcement, resignation, draw offer/accept, spectator block, participant chat", async () => {
  const aliceDb = dbFor(testEnv.authenticatedContext(ALICE_UID));
  const bobDb = dbFor(testEnv.authenticatedContext(BOB_UID));
  const charlieDb = dbFor(testEnv.authenticatedContext(CHARLIE_UID));
  const ts = pastTs(5000);

  await assertSucceeds(
    aliceDb.collection("games").doc("g_1").set(initialGamePayload(ALICE_UID, BOB_UID, ts))
  );

  // Live watch & my games queries match repository
  await assertSucceeds(charlieDb.collection("games").where("status", "==", "active").limit(20).get());
  await assertSucceeds(aliceDb.collection("games").where("participantUids", "array-contains", ALICE_UID).limit(30).get());

  // Bob cannot play White's opening move
  await assertFails(
    bobDb.collection("games").doc("g_1").update({
      fen: "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1",
      pgn: "1. e4",
      lastMoveUci: "e2e4",
      moveCount: 1,
      turn: "b",
      whiteTimeMs: 300000,
      blackTimeMs: 300000,
      drawOfferBy: "",
      status: "active",
      result: "",
      resultReason: "",
      winnerUid: "",
      updatedAt: pastTs(2000),
    })
  );

  // Alice plays 1. e4 legitimately
  await assertSucceeds(
    aliceDb.collection("games").doc("g_1").update({
      fen: "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1",
      pgn: "1. e4",
      lastMoveUci: "e2e4",
      moveCount: 1,
      turn: "b",
      whiteTimeMs: 300000,
      blackTimeMs: 300000,
      drawOfferBy: "",
      status: "active",
      result: "",
      resultReason: "",
      winnerUid: "",
      updatedAt: pastTs(1500),
    })
  );

  // Non-participant Charlie cannot tamper with game or send chat
  await assertFails(
    charlieDb.collection("games").doc("g_1").update({
      drawOfferBy: CHARLIE_UID,
      updatedAt: pastTs(1200),
    })
  );
  await assertFails(
    charlieDb.collection("games").doc("g_1").collection("chat").doc("c_bad").set({
      senderUid: CHARLIE_UID,
      senderName: "Charlie",
      text: "Intruder message",
      participantUids: [ALICE_UID, CHARLIE_UID],
      createdAt: pastTs(1100),
    })
  );

  // Participant Alice can post and read game chat
  await assertSucceeds(
    aliceDb.collection("games").doc("g_1").collection("chat").doc("c_1").set({
      senderUid: ALICE_UID,
      senderName: "AliceGM",
      text: "Good luck, have fun!",
      participantUids: [ALICE_UID, BOB_UID],
      createdAt: pastTs(1000),
    })
  );
  await assertSucceeds(
    bobDb.collection("games").doc("g_1").collection("chat")
      .where("participantUids", "array-contains", BOB_UID).limit(50).get()
  );

  // Draw offer & acceptance
  await assertSucceeds(
    aliceDb.collection("games").doc("g_1").update({
      drawOfferBy: ALICE_UID,
      updatedAt: pastTs(900),
    })
  );
  // Alice cannot accept her own draw offer
  await assertFails(
    aliceDb.collection("games").doc("g_1").update({
      status: "finished",
      result: "1/2-1/2",
      resultReason: "Draw by agreement",
      winnerUid: "",
      drawOfferBy: "",
      updatedAt: pastTs(800),
    })
  );
  // Bob accepts Alice's draw offer
  await assertSucceeds(
    bobDb.collection("games").doc("g_1").update({
      status: "finished",
      result: "1/2-1/2",
      resultReason: "Draw by agreement",
      winnerUid: "",
      drawOfferBy: "",
      updatedAt: pastTs(700),
    })
  );
  // Terminal finished game rejects further updates
  await assertFails(
    bobDb.collection("games").doc("g_1").update({
      drawOfferBy: BOB_UID,
      updatedAt: pastTs(100),
    })
  );
});

test("Friendships & Direct Messages batch (existsAfter parent thread creation + isolation)", async () => {
  const aliceDb = dbFor(testEnv.authenticatedContext(ALICE_UID));
  const bobDb = dbFor(testEnv.authenticatedContext(BOB_UID));
  const charlieDb = dbFor(testEnv.authenticatedContext(CHARLIE_UID));
  const ts = pastTs(3000);
  const members = [ALICE_UID, BOB_UID].sort();
  const fid = members.join("_");

  await assertSucceeds(
    aliceDb.collection("friendships").doc(fid).set({
      requesterUid: ALICE_UID,
      recipientUid: BOB_UID,
      memberUids: members,
      requesterName: "AliceGM",
      recipientName: "BobIM",
      status: "pending",
      onlineStatus: "online",
      createdAt: ts,
      updatedAt: ts,
    })
  );
  // Requester Alice cannot self-accept her own friend request
  await assertFails(
    aliceDb.collection("friendships").doc(fid).update({
      status: "accepted",
      updatedAt: pastTs(2000),
    })
  );
  // Recipient Bob accepts
  await assertSucceeds(
    bobDb.collection("friendships").doc(fid).update({
      status: "accepted",
      updatedAt: pastTs(1800),
    })
  );
  await assertFails(
    charlieDb.collection("friendships").where("memberUids", "array-contains", ALICE_UID).get()
  );

  // Batch create thread + first direct message (exercises existsAfter / getAfter)
  const batch = aliceDb.batch();
  const threadRef = aliceDb.collection("message_threads").doc(fid);
  const msgRef = threadRef.collection("messages").doc("dm_1");
  batch.set(threadRef, {
    memberUids: members,
    lastMessage: "Want a 5+3 rematch?",
    createdAt: pastTs(1500),
    updatedAt: pastTs(1500),
  });
  batch.set(msgRef, {
    senderUid: ALICE_UID,
    senderName: "AliceGM",
    text: "Want a 5+3 rematch?",
    memberUids: members,
    createdAt: pastTs(1500),
  });
  await assertSucceeds(batch.commit());

  await assertSucceeds(
    bobDb.collection("message_threads").doc(fid).collection("messages")
      .where("memberUids", "array-contains", BOB_UID).limit(50).get()
  );
  await assertFails(
    charlieDb.collection("message_threads").doc(fid).collection("messages").doc("dm_1").get()
  );
});

test("Studies, Clubs, Teams, Tournaments & Moderation Admin Controls", async () => {
  const aliceDb = dbFor(testEnv.authenticatedContext(ALICE_UID));
  const bobDb = dbFor(testEnv.authenticatedContext(BOB_UID));
  const adminDb = dbFor(testEnv.authenticatedContext(ADMIN_UID));
  const ts = pastTs(3000);

  // Seed Bob profile & Admin doc
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const adminCtx = dbFor(ctx);
    await adminCtx.collection("admins").doc(ADMIN_UID).set({ role: "admin" });
  });

  // Cloud study create + public query + non-owner delete rejected
  await assertSucceeds(
    aliceDb.collection("cloud_studies").doc("study_1").set({
      ownerUid: ALICE_UID,
      ownerName: "AliceGM",
      title: "Ruy Lopez Marshall Attack",
      description: "Key sidelines",
      pgn: "1. e4 e5 2. Nf3 Nc6 3. Bb5",
      tags: ["opening"],
      publicVisible: true,
      collaboratorUids: [],
      chapterCount: 3,
      createdAt: ts,
      updatedAt: ts,
    })
  );
  await assertSucceeds(bobDb.collection("cloud_studies").where("publicVisible", "==", true).limit(30).get());
  await assertFails(bobDb.collection("cloud_studies").doc("study_1").delete());

  // Club create + Bob self-join (+1 member)
  await assertSucceeds(
    aliceDb.collection("clubs").doc("club_1").set({
      ownerUid: ALICE_UID,
      name: "Dhaka Knights",
      description: "Tactics & Arena",
      countryIso: "BD",
      memberUids: [ALICE_UID],
      memberCount: 1,
      publicVisible: true,
      createdAt: ts,
      updatedAt: ts,
    })
  );
  await assertSucceeds(
    bobDb.collection("clubs").doc("club_1").update({
      memberUids: [ALICE_UID, BOB_UID],
      memberCount: 2,
      updatedAt: pastTs(1000),
    })
  );

  // Tournament batch create + Bob join + standings query
  const createTour = aliceDb.batch();
  const tourRef = aliceDb.collection("tournaments").doc("tour_1");
  createTour.set(tourRef, {
    creatorUid: ALICE_UID,
    name: "Weekend Blitz Arena",
    format: "arena",
    variant: "STANDARD",
    timeControl: "3+2",
    ratedGame: true,
    status: "active",
    round: 1,
    maxRounds: 5,
    participantUids: [ALICE_UID],
    publicVisible: true,
    createdAt: ts,
    updatedAt: ts,
  });
  createTour.set(tourRef.collection("entries").doc(ALICE_UID), {
    userId: ALICE_UID,
    username: "AliceGM",
    rating: 1500,
    points: 0,
    streak: 0,
    gamesPlayed: 0,
    publicVisible: true,
    createdAt: ts,
  });
  await assertSucceeds(createTour.commit());

  const joinTour = bobDb.batch();
  joinTour.update(bobDb.collection("tournaments").doc("tour_1"), {
    participantUids: [ALICE_UID, BOB_UID],
    updatedAt: pastTs(500),
  });
  joinTour.set(bobDb.collection("tournaments").doc("tour_1").collection("entries").doc(BOB_UID), {
    userId: BOB_UID,
    username: "BobIM",
    rating: 1500,
    points: 0,
    streak: 0,
    gamesPlayed: 0,
    publicVisible: true,
    createdAt: pastTs(500),
  });
  await assertSucceeds(joinTour.commit());
  await assertSucceeds(
    bobDb.collection("tournaments").doc("tour_1").collection("entries")
      .where("publicVisible", "==", true).limit(50).get()
  );

  // Abuse report: reporter creates open report; Bob cannot read/resolve; admin can read & resolve
  await assertSucceeds(
    aliceDb.collection("abuse_reports").doc("rep_1").set({
      reporterUid: ALICE_UID,
      targetUid: BOB_UID,
      category: "Stalling",
      details: "Opponent stalled 5 minutes in a lost position.",
      status: "open",
      createdAt: ts,
      updatedAt: ts,
    })
  );
  await assertFails(bobDb.collection("abuse_reports").doc("rep_1").get());
  await assertFails(aliceDb.collection("abuse_reports").doc("rep_1").update({
    status: "reviewed",
    updatedAt: pastTs(100),
  }));
  await assertSucceeds(adminDb.collection("abuse_reports").limit(40).get());
  await assertSucceeds(adminDb.collection("abuse_reports").doc("rep_1").update({
    status: "reviewed",
    updatedAt: pastTs(100),
  }));

  // Admins collection cannot be written by any client
  await assertFails(aliceDb.collection("admins").doc(ALICE_UID).set({ role: "admin" }));
});
