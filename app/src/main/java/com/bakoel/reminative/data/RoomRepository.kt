package com.bakoel.reminative.data

import com.bakoel.reminative.engine.Card
import com.bakoel.reminative.engine.DiscardEntry
import com.bakoel.reminative.engine.Meld
import com.bakoel.reminative.engine.PlayerState
import com.bakoel.reminative.engine.Rank
import com.bakoel.reminative.engine.RemiRuleEngine
import com.bakoel.reminative.engine.Suit
import com.bakoel.reminative.engine.TurnActionOutcome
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
    val roundNumber: Int = 0,
    val turnDirection: Int = 1, // 1 = searah, -1 = berbalik
    val currentTurnSeat: Int = 0,
    val jokerTemplate: Card? = null,
    val players: List<PlayerState> = emptyList(),
    val drawPile: List<Card> = emptyList(),
    val discardPile: List<DiscardEntry> = emptyList()
)

class RoomRepository(
    private val database: FirebaseDatabase = FirebaseDatabase.getInstance()
) {
    private val roomsRef = database.getReference("remi_rooms")

    suspend fun createRoom(hostId: String, hostName: String): Result<String> {
        return try {
            var code = ""
            repeat(10) {
                val candidate = Random.nextInt(1000, 10000).toString()
                val snap = roomsRef.child(candidate).get().await()
                if (!snap.exists()) {
                    code = candidate
                    return@repeat
                }
            }
            if (code.isEmpty()) {
                code = (1000 + (System.currentTimeMillis() % 9000).toInt()).toString()
            }

            val initialPlayerMap = mapOf(
                "id" to hostId,
                "name" to hostName,
                "seatIndex" to 0,
                "score" to 0,
                "hand" to emptyList<Any>(),
                "melds" to emptyList<Any>()
            )

            val roomData = mapOf<String, Any>(
                "roomCode" to code,
                "hostId" to hostId,
                "status" to "LOBBY",
                "roundNumber" to 0,
                "turnDirection" to 1,
                "currentTurnSeat" to 0,
                "players" to mapOf(hostId to initialPlayerMap),
                "drawPile" to emptyList<Any>(),
                "discardPile" to emptyList<Any>()
            )

            roomsRef.child(code).setValue(roomData).await()
            Result.success(code)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun joinRoom(roomCode: String, playerId: String, playerName: String): Result<Unit> {
        return try {
            val snap = roomsRef.child(roomCode).get().await()
            if (!snap.exists()) {
                return Result.failure(IllegalArgumentException("Room $roomCode tidak ditemukan."))
            }

            val existingPlayers = parsePlayers(snap.child("players"))
            if (existingPlayers.size >= 10 && existingPlayers.none { it.id == playerId }) {
                return Result.failure(IllegalStateException("Room sudah penuh (maksimal 10 pemain)."))
            }

            val existing = existingPlayers.firstOrNull { it.id == playerId }
            val seatIndex = existing?.seatIndex ?: existingPlayers.size
            val score = existing?.score ?: 0

            val playerMap = mapOf(
                "id" to playerId,
                "name" to playerName,
                "seatIndex" to seatIndex,
                "score" to score,
                "hand" to (existing?.hand?.map { cardToMap(it) } ?: emptyList<Any>()),
                "melds" to (existing?.melds?.map { meldToMap(it) } ?: emptyList<Any>())
            )

            roomsRef.child(roomCode).child("players").child(playerId).setValue(playerMap).await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun addBotPlayer(roomCode: String): Result<Unit> {
        return try {
            val snap = roomsRef.child(roomCode).get().await()
            if (!snap.exists()) {
                return Result.failure(IllegalArgumentException("Room $roomCode tidak ditemukan."))
            }
            val currentStatus = snap.child("status").getValue(String::class.java) ?: "LOBBY"
            if (currentStatus != "LOBBY") {
                return Result.failure(IllegalStateException("Bot hanya bisa ditambahkan saat di LOBBY."))
            }

            val existingPlayers = parsePlayers(snap.child("players")).sortedBy { it.seatIndex }
            if (existingPlayers.size >= 10) {
                return Result.failure(IllegalStateException("Room sudah penuh (maksimal 10 pemain)."))
            }

            val botNumber = existingPlayers.count { it.id.startsWith("bot_") } + 1
            var botId = "bot_$botNumber"
            var counter = botNumber
            while (existingPlayers.any { it.id == botId }) {
                counter += 1
                botId = "bot_$counter"
            }

            val botMap = mapOf(
                "id" to botId,
                "name" to "Bot Remi $botNumber",
                "seatIndex" to existingPlayers.size,
                "score" to 0,
                "hand" to emptyList<Any>(),
                "melds" to emptyList<Any>()
            )

            roomsRef.child(roomCode).child("players").child(botId).setValue(botMap).await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun startNewRound(roomCode: String): Result<Unit> {
        return try {
            val snap = roomsRef.child(roomCode).get().await()
            if (!snap.exists()) {
                return Result.failure(IllegalArgumentException("Room tidak ditemukan."))
            }

            val sortedPlayers = parsePlayers(snap.child("players")).sortedBy { it.seatIndex }
            val playerCount = sortedPlayers.size
            if (playerCount !in 2..10) {
                return Result.failure(IllegalStateException("Butuh 2 sampai 10 pemain untuk memulai."))
            }

            val currentRound = (snap.child("roundNumber").getValue(Int::class.java) ?: 0) + 1
            val currentDirection = snap.child("turnDirection").getValue(Int::class.java) ?: 1

            val deck = RemiRuleEngine.createDeck(playerCount = playerCount, shuffle = true).toMutableList()
            val cardsPerPlayer = RemiRuleEngine.initialCardsPerPlayer(playerCount)

            val dealtPlayers = sortedPlayers.map { player ->
                val hand = mutableListOf<Card>()
                repeat(cardsPerPlayer) {
                    if (deck.isNotEmpty()) {
                        hand.add(deck.removeAt(deck.lastIndex))
                    }
                }
                player.copy(
                    hand = hand,
                    melds = emptyList()
                )
            }

            val jokerTemplate = if (deck.isNotEmpty()) {
                deck.removeAt(deck.lastIndex)
            } else {
                Card(id = "joker-fallback", rank = Rank.ACE, suit = Suit.SPADES)
            }

            val firstDiscardCard = if (deck.isNotEmpty()) {
                deck.removeAt(deck.lastIndex)
            } else {
                Card(id = "discard-fallback", rank = Rank.TWO, suit = Suit.HEARTS)
            }

            val initialDiscard = listOf(
                DiscardEntry(card = firstDiscardCard, discardedByPlayerId = "")
            )

            val starterSeat = dealtPlayers.firstOrNull()?.seatIndex ?: 0
            val playersMap = dealtPlayers.associate { p ->
                p.id to mapOf(
                    "id" to p.id,
                    "name" to p.name,
                    "seatIndex" to p.seatIndex,
                    "score" to p.score,
                    "hand" to p.hand.map { cardToMap(it) },
                    "melds" to p.melds.map { meldToMap(it) }
                )
            }

            val updates = mapOf<String, Any>(
                "status" to "PLAYING",
                "roundNumber" to currentRound,
                "turnDirection" to currentDirection,
                "currentTurnSeat" to starterSeat,
                "jokerTemplate" to cardToMap(jokerTemplate),
                "drawPile" to deck.map { cardToMap(it) },
                "discardPile" to initialDiscard.map { entry ->
                    mapOf(
                        "card" to cardToMap(entry.card),
                        "discardedByPlayerId" to entry.discardedByPlayerId
                    )
                },
                "players" to playersMap
            )

            roomsRef.child(roomCode).updateChildren(updates).await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun applyTurnOutcome(roomCode: String, outcome: TurnActionOutcome): Result<Unit> {
        return try {
            val playersMap = outcome.nextPlayers.associate { p ->
                p.id to mapOf(
                    "id" to p.id,
                    "name" to p.name,
                    "seatIndex" to p.seatIndex,
                    "score" to p.score,
                    "hand" to p.hand.map { cardToMap(it) },
                    "melds" to p.melds.map { meldToMap(it) }
                )
            }

            val updates = mapOf<String, Any>(
                "status" to if (outcome.roundEnded) "ROUND_END" else "PLAYING",
                "turnDirection" to outcome.nextTurnDirection,
                "currentTurnSeat" to outcome.nextTurnSeat,
                "drawPile" to outcome.nextDrawPile.map { cardToMap(it) },
                "discardPile" to outcome.nextDiscardPile.map { entry ->
                    mapOf(
                        "card" to cardToMap(entry.card),
                        "discardedByPlayerId" to entry.discardedByPlayerId
                    )
                },
                "players" to playersMap
            )

            roomsRef.child(roomCode).updateChildren(updates).await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun observeRoom(roomCode: String): Flow<RoomSnapshot?> = callbackFlow {
        val ref = roomsRef.child(roomCode)
        val listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                if (!snapshot.exists()) {
                    trySend(null)
                    return
                }
                val roomCodeVal = snapshot.child("roomCode").getValue(String::class.java) ?: roomCode
                val hostIdVal = snapshot.child("hostId").getValue(String::class.java) ?: ""
                val statusVal = snapshot.child("status").getValue(String::class.java) ?: "LOBBY"
                val roundNumberVal = snapshot.child("roundNumber").getValue(Int::class.java) ?: 0
                val turnDirectionVal = snapshot.child("turnDirection").getValue(Int::class.java) ?: 1
                val currentTurnSeatVal = snapshot.child("currentTurnSeat").getValue(Int::class.java) ?: 0
                val jokerVal = parseCard(snapshot.child("jokerTemplate"))
                val playersVal = parsePlayers(snapshot.child("players")).sortedBy { it.seatIndex }
                val drawPileVal = parseCardList(snapshot.child("drawPile"))
                val discardPileVal = parseDiscardPile(snapshot.child("discardPile"))

                trySend(
                    RoomSnapshot(
                        roomCode = roomCodeVal,
                        hostId = hostIdVal,
                        status = statusVal,
                        roundNumber = roundNumberVal,
                        turnDirection = turnDirectionVal,
                        currentTurnSeat = currentTurnSeatVal,
                        jokerTemplate = jokerVal,
                        players = playersVal,
                        drawPile = drawPileVal,
                        discardPile = discardPileVal
                    )
                )
            }

            override fun onCancelled(error: DatabaseError) {
                close(error.toException())
            }
        }
        ref.addValueEventListener(listener)
        awaitClose { ref.removeEventListener(listener) }
    }

    private fun parsePlayers(playersSnap: DataSnapshot): List<PlayerState> {
        val list = mutableListOf<PlayerState>()
        for (pSnap in playersSnap.children) {
            val id = pSnap.child("id").getValue(String::class.java) ?: pSnap.key ?: continue
            val name = pSnap.child("name").getValue(String::class.java) ?: "Pemain"
            val seatIndex = pSnap.child("seatIndex").getValue(Int::class.java) ?: 0
            val score = pSnap.child("score").getValue(Int::class.java) ?: 0
            val hand = parseCardList(pSnap.child("hand"))
            val melds = parseMelds(pSnap.child("melds"))
            list.add(
                PlayerState(
                    id = id,
                    name = name,
                    seatIndex = seatIndex,
                    hand = hand,
                    melds = melds,
                    score = score
                )
            )
        }
        return list
    }

    private fun parseCardList(listSnap: DataSnapshot): List<Card> {
        val result = mutableListOf<Card>()
        for (item in listSnap.children) {
            parseCard(item)?.let { result.add(it) }
        }
        return result
    }

    private fun parseCard(cardSnap: DataSnapshot): Card? {
        if (!cardSnap.exists()) return null
        val id = cardSnap.child("id").getValue(String::class.java) ?: return null
        val rankName = cardSnap.child("rank").getValue(String::class.java) ?: return null
        val suitName = cardSnap.child("suit").getValue(String::class.java) ?: return null
        val rank = runCatching { Rank.valueOf(rankName) }.getOrNull() ?: return null
        val suit = runCatching { Suit.valueOf(suitName) }.getOrNull() ?: return null
        return Card(id = id, rank = rank, suit = suit)
    }

    private fun parseDiscardPile(discardSnap: DataSnapshot): List<DiscardEntry> {
        val list = mutableListOf<DiscardEntry>()
        for (item in discardSnap.children) {
            val card = parseCard(item.child("card")) ?: continue
            val discardedBy = item.child("discardedByPlayerId").getValue(String::class.java) ?: ""
            list.add(DiscardEntry(card = card, discardedByPlayerId = discardedBy))
        }
        return list
    }

    private fun parseMelds(meldsSnap: DataSnapshot): List<Meld> {
        val result = mutableListOf<Meld>()
        for (mSnap in meldsSnap.children) {
            val cards = parseCardList(mSnap.child("cards"))
            if (cards.isEmpty()) continue
            val effMap = mutableMapOf<String, Rank>()
            for (effItem in mSnap.child("effectiveRanks").children) {
                val k = effItem.key ?: continue
                val rName = effItem.getValue(String::class.java) ?: continue
                val r = runCatching { Rank.valueOf(rName) }.getOrNull() ?: continue
                effMap[k] = r
            }
            result.add(Meld(cards = cards, effectiveRanks = effMap))
        }
        return result
    }

    private fun cardToMap(card: Card): Map<String, Any> = mapOf(
        "id" to card.id,
        "rank" to card.rank.name,
        "suit" to card.suit.name
    )

    private fun meldToMap(meld: Meld): Map<String, Any> = mapOf(
        "cards" to meld.cards.map { cardToMap(it) },
        "effectiveRanks" to meld.effectiveRanks.mapValues { it.value.name }
    )
}
