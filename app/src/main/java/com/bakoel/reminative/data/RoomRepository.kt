package com.bakoel.reminative.data

import com.bakoel.reminative.engine.Card
import com.bakoel.reminative.engine.DiscardEntry
import com.bakoel.reminative.engine.Meld
import com.bakoel.reminative.engine.PlayerState
import com.bakoel.reminative.engine.Rank
import com.bakoel.reminative.engine.RemiRuleEngine
import com.bakoel.reminative.engine.Suit
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import kotlin.random.Random

data class RoomSnapshot(
    val roomCode: String = "",
    val hostId: String = "",
    val status: String = "LOBBY", // LOBBY, PLAYING, ROUND_END
    val turnDirection: Int = 1,
    val currentTurnSeat: Int = 0,
    val jokerTemplate: Card? = null,
    val drawPile: List<Card> = emptyList(),
    val discardPile: List<DiscardEntry> = emptyList(),
    val players: List<PlayerState> = emptyList()
)

class RoomRepository(
    private val db: FirebaseDatabase = FirebaseDatabase.getInstance()
) {
    private fun roomsRef() = db.getReference("remi_rooms")

    private fun generateRoomCode(): String {
        return Random.nextInt(1000, 10000).toString()
    }

    suspend fun createRoom(hostId: String, hostName: String): Result<String> {
        return runCatching {
            var code = generateRoomCode()
            while (roomsRef().child(code).get().await().exists()) {
                code = generateRoomCode()
            }

            val hostPlayer = mapOf(
                "id" to hostId,
                "name" to hostName,
                "seatIndex" to 0,
                "score" to 0,
                "hand" to emptyList>(),
                "melds" to emptyList>()
            )

            val roomData = mapOf(
                "roomCode" to code,
                "hostId" to hostId,
                "status" to "LOBBY",
                "turnDirection" to 1,
                "currentTurnSeat" to 0,
                "players" to mapOf(hostId to hostPlayer),
                "drawPile" to emptyList>(),
                "discardPile" to emptyList>()
            )

            roomsRef().child(code).setValue(roomData).await()
            code
        }
    }

    suspend fun joinRoom(roomCode: String, playerId: String, playerName: String): Result<Unit> {
        return runCatching {
            val snap = roomsRef().child(roomCode).get().await()
            require(snap.exists()) { "Room dengan kode $roomCode tidak ditemukan." }

            val status = snap.child("status").getValue(String::class.java) ?: "LOBBY"
            require(status == "LOBBY") { "Permainan sudah dimulai." }

            val playersSnap = snap.child("players")
            val currentCount = playersSnap.childrenCount.toInt()
            require(currentCount < 10) { "Room sudah penuh (maksimal 10 pemain)." }
            require(!playersSnap.hasChild(playerId)) { "Pemain sudah berada di room." }

            val newPlayer = mapOf(
                "id" to playerId,
                "name" to playerName,
                "seatIndex" to currentCount,
                "score" to 0,
                "hand" to emptyList>(),
                "melds" to emptyList>()
            )

            roomsRef().child(roomCode).child("players").child(playerId).setValue(newPlayer).await()
        }
    }

    suspend fun startNewRound(roomCode: String): Result<Unit> {
        return runCatching {
            val snap = roomsRef().child(roomCode).get().await()
            require(snap.exists()) { "Room tidak ditemukan." }

            val players = parsePlayers(snap.child("players")).sortedBy { it.seatIndex }
            require(players.size in 2..10) { "Jumlah pemain harus 2 sampai 10 orang." }

            val cardsPerPlayer = RemiRuleEngine.initialCardsPerPlayer(players.size)
            val deck = RemiRuleEngine.createDeck(players.size, shuffle = true).toMutableList()

            val updatedPlayersMap = mutableMapOf<String, Any>()
            for (p in players) {
                val dealt = mutableListOf<Card>()
                repeat(cardsPerPlayer) {
                    if (deck.isNotEmpty()) dealt.add(deck.removeFirst())
                }
                updatedPlayersMap[p.id] = mapOf(
                    "id" to p.id,
                    "name" to p.name,
                    "seatIndex" to p.seatIndex,
                    "score" to p.score,
                    "hand" to dealt.map { it.toMap() },
                    "melds" to emptyList>()
                )
            }

            require(deck.isNotEmpty()) { "Deck tidak cukup untuk menentukan Joker." }
            val jokerTemplate = deck.random()
            val prevDirection = snap.child("turnDirection").getValue(Int::class.java) ?: 1

            val updates = mapOf<String, Any?>(
                "status" to "PLAYING",
                "turnDirection" to prevDirection,
                "currentTurnSeat" to 0,
                "jokerTemplate" to jokerTemplate.toMap(),
                "drawPile" to deck.map { it.toMap() },
                "discardPile" to emptyList>(),
                "players" to updatedPlayersMap
            )

            roomsRef().child(roomCode).updateChildren(updates).await()
        }
    }

    fun observeRoom(roomCode: String): Flow<RoomSnapshot?> = callbackFlow {
        val ref = roomsRef().child(roomCode)
        val listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                if (!snapshot.exists()) {
                    trySend(null)
                    return
                }
                val room = RoomSnapshot(
                    roomCode = snapshot.child("roomCode").getValue(String::class.java) ?: roomCode,
                    hostId = snapshot.child("hostId").getValue(String::class.java) ?: "",
                    status = snapshot.child("status").getValue(String::class.java) ?: "LOBBY",
                    turnDirection = snapshot.child("turnDirection").getValue(Int::class.java) ?: 1,
                    currentTurnSeat = snapshot.child("currentTurnSeat").getValue(Int::class.java) ?: 0,
                    jokerTemplate = parseCard(snapshot.child("jokerTemplate")),
                    drawPile = parseCardList(snapshot.child("drawPile")),
                    discardPile = parseDiscardList(snapshot.child("discardPile")),
                    players = parsePlayers(snapshot.child("players")).sortedBy { it.seatIndex }
                )
                trySend(room)
            }

            override fun onCancelled(error: DatabaseError) {
                close(error.toException())
            }
        }
        ref.addValueEventListener(listener)
        awaitClose { ref.removeEventListener(listener) }
    }

    private fun Card.toMap(): Map<String, Any> = mapOf(
        "id" to id,
        "rank" to rank.name,
        "suit" to suit.name
    )

    private fun parseCard(snap: DataSnapshot): Card? {
        if (!snap.exists()) return null
        val id = snap.child("id").getValue(String::class.java) ?: return null
        val rankName = snap.child("rank").getValue(String::class.java) ?: return null
        val suitName = snap.child("suit").getValue(String::class.java) ?: return null
        val rank = runCatching { Rank.valueOf(rankName) }.getOrNull() ?: return null
        val suit = runCatching { Suit.valueOf(suitName) }.getOrNull() ?: return null
        return Card(id = id, rank = rank, suit = suit)
    }

    private fun parseCardList(snap: DataSnapshot): List<Card> {
        if (!snap.exists()) return emptyList()
        return snap.children.mapNotNull { parseCard(it) }
    }

    private fun parseDiscardList(snap: DataSnapshot): List<DiscardEntry> {
        if (!snap.exists()) return emptyList()
        return snap.children.mapNotNull { child ->
            val card = parseCard(child.child("card")) ?: return@mapNotNull null
            val byId = child.child("discardedByPlayerId").getValue(String::class.java) ?: ""
            DiscardEntry(card = card, discardedByPlayerId = byId)
        }
    }

    private fun parseMelds(snap: DataSnapshot): List<Meld> {
        if (!snap.exists()) return emptyList()
        return snap.children.mapNotNull { meldSnap ->
            val cards = parseCardList(meldSnap.child("cards"))
            if (cards.isEmpty()) return@mapNotNull null
            val effMap = mutableMapOf<String, Rank>()
            meldSnap.child("effectiveRanks").children.forEach { entry ->
                val key = entry.key ?: return@forEach
                val valStr = entry.getValue(String::class.java) ?: return@forEach
                runCatching { Rank.valueOf(valStr) }.getOrNull()?.let { effMap[key] = it }
            }
            Meld(cards = cards, effectiveRanks = effMap)
        }
    }

    private fun parsePlayers(snap: DataSnapshot): List<PlayerState> {
        if (!snap.exists()) return emptyList()
        return snap.children.mapNotNull { pSnap ->
            val id = pSnap.child("id").getValue(String::class.java) ?: return@mapNotNull null
            val name = pSnap.child("name").getValue(String::class.java) ?: "Pemain"
            val seatIndex = pSnap.child("seatIndex").getValue(Int::class.java) ?: 0
            val score = pSnap.child("score").getValue(Int::class.java) ?: 0
            val hand = parseCardList(pSnap.child("hand"))
            val melds = parseMelds(pSnap.child("melds"))
            PlayerState(
                id = id,
                name = name,
                seatIndex = seatIndex,
                hand = hand,
                melds = melds,
                score = score
            )
        }
    }
}
