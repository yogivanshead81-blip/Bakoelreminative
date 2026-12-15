package com.bakoel.reminative.engine

import kotlin.math.abs

enum class Suit(val symbol: String, val label: String) {
    HEARTS("♥", "Hati"),
    DIAMONDS("♦", "Wajik"),
    CLUBS("♣", "Keriting"),
    SPADES("♠", "Sekop")
}

enum class Rank(val order: Int, val label: String, val basePoints: Int) {
    TWO(2, "2", 5),
    THREE(3, "3", 5),
    FOUR(4, "4", 5),
    FIVE(5, "5", 5),
    SIX(6, "6", 5),
    SEVEN(7, "7", 5),
    EIGHT(8, "8", 5),
    NINE(9, "9", 5),
    TEN(10, "10", 5),
    JACK(11, "J", 10),
    QUEEN(12, "Q", 10),
    KING(13, "K", 10),
    ACE(14, "A", 15);

    val isNumber: Boolean get() = order in 2..10
    val isRoyal: Boolean get() = order in 11..13
    val isAce: Boolean get() = this == ACE
}

data class Card(
    val id: String,
    val rank: Rank,
    val suit: Suit
)

data class Meld(
    val cards: List<Card>,
    val effectiveRanks: Map<String, Rank>
)

data class DiscardEntry(
    val card: Card,
    val discardedByPlayerId: String
)

data class PlayerState(
    val id: String,
    val name: String,
    val seatIndex: Int,
    val hand: List<Card> = emptyList(),
    val melds: List<Meld> = emptyList(),
    val score: Int = 0
)

data class RoundEndResult(
    val reason: String,
    val winnerId: String?,
    val turnDirectionNextRound: Int,
    val roundScoreDeltas: Map<String, Int>
)

object RemiRuleEngine {

    fun createDeck(playerCount: Int, shuffle: Boolean = true): List<Card> {
        val deckCount = if (playerCount >= 6) 2 else 1
        val list = mutableListOf<Card>()
        for (d in 0 until deckCount) {
            for (suit in Suit.entries) {
                for (rank in Rank.entries) {
                    list.add(Card(id = "${d}_${suit.name}_${rank.name}", rank = rank, suit = suit))
                }
            }
        }
        return if (shuffle) list.shuffled() else list
    }

    fun initialCardsPerPlayer(playerCount: Int): Int {
        require(playerCount in 2..10) { "Jumlah pemain harus antara 2 sampai 10." }
        return if (playerCount % 2 == 0) 6 else 7
    }

    fun isJoker(card: Card, jokerTemplate: Card): Boolean {
        return card.rank == jokerTemplate.rank
    }

    fun isJokerAllowedWithTargetRank(jokerRank: Rank, targetRank: Rank): Boolean {
        return when {
            jokerRank.isNumber -> targetRank.isNumber
            jokerRank.isRoyal -> targetRank.isNumber || targetRank.isRoyal
            jokerRank.isAce -> targetRank.isNumber || targetRank.isAce
            else -> false
        }
    }

    fun validateAndBuildMeld(cards: List<Card>, jokerTemplate: Card): Meld? {
        if (cards.size < 3) return null

        val allCanBeAce = cards.all { card ->
            if (card.rank == Rank.ACE) true
            else if (isJoker(card, jokerTemplate)) isJokerAllowedWithTargetRank(jokerTemplate.rank, Rank.ACE)
            else false
        }
        if (allCanBeAce) {
            val map = cards.associate { it.id to Rank.ACE }
            return Meld(cards = cards, effectiveRanks = map)
        }

        val nonJokerCards = cards.filterNot { isJoker(it, jokerTemplate) }
        if (nonJokerCards.isEmpty()) return null

        val targetSuit = nonJokerCards.first().suit
        if (nonJokerCards.any { it.suit != targetSuit }) return null

        val distinctOrders = nonJokerCards.map { it.rank.order }
        if (distinctOrders.size != distinctOrders.distinct().size) return null

        val minOrder = distinctOrders.minOrNull()!!
        val maxOrder = distinctOrders.maxOrNull()!!
        val neededSpan = maxOrder - minOrder + 1

        if (neededSpan > cards.size) return null

        val presentOrders = nonJokerCards.associate { it.rank.order to it.rank }
        val jokers = cards.filter { isJoker(it, jokerTemplate) }

        val effectiveRanks = mutableMapOf<String, Rank>()
        for (c in nonJokerCards) {
            effectiveRanks[c.id] = c.rank
        }

        val missingOrders = (minOrder..maxOrder).filter { !presentOrders.containsKey(it) }.toMutableList()
        if (missingOrders.size > jokers.size) return null

        val assignedOrders = mutableSetOf<Int>().apply { addAll(distinctOrders) }
        val jokerQueue = jokers.toMutableList()

        for (missingOrder in missingOrders) {
            val rankForSlot = Rank.entries.firstOrNull { it.order == missingOrder } ?: return null
            if (!isJokerAllowedWithTargetRank(jokerTemplate.rank, rankForSlot)) return null
            val jokerCard = jokerQueue.removeFirst()
            effectiveRanks[jokerCard.id] = rankForSlot
            assignedOrders.add(missingOrder)
        }

        while (jokerQueue.isNotEmpty()) {
            val currentMin = assignedOrders.minOrNull()!!
            val currentMax = assignedOrders.maxOrNull()!!
            val nextUp = currentMax + 1
            val nextDown = currentMin - 1

            val chosenOrder = when {
                nextUp <= Rank.KING.order -> nextUp
                nextDown >= Rank.TWO.order -> nextDown
                else -> return null
            }
            val rankForSlot = Rank.entries.firstOrNull { it.order == chosenOrder } ?: return null
            if (!isJokerAllowedWithTargetRank(jokerTemplate.rank, rankForSlot)) return null

            val jokerCard = jokerQueue.removeFirst()
            effectiveRanks[jokerCard.id] = rankForSlot
            assignedOrders.add(chosenOrder)
        }

        val sortedOrders = assignedOrders.sorted()
        for (i in 1 until sortedOrders.size) {
            if (sortedOrders[i] - sortedOrders[i - 1] != 1) return null
        }

        return Meld(cards = cards, effectiveRanks = effectiveRanks)
    }

    fun canTakeFromDiscardWithBottomMeld(
        discardPile: List<DiscardEntry>,
        fromIndex: Int,
        handCardsUsed: List<Card>,
        jokerTemplate: Card
    ): Meld? {
        if (fromIndex !in discardPile.indices) return null
        if (handCardsUsed.size < 2) return null

        val bottomTakenCard = discardPile[fromIndex].card
        val meldCandidate = handCardsUsed + bottomTakenCard
        return validateAndBuildMeld(meldCandidate, jokerTemplate)
    }

    fun canDiscardCard(card: Card, player: PlayerState, jokerTemplate: Card): Result<Unit> {
        if (!player.hand.any { it.id == card.id }) {
            return Result.failure(IllegalArgumentException("Kartu tidak ada di tangan."))
        }
        if (card.rank == Rank.ACE && !isJoker(card, jokerTemplate) && player.melds.isEmpty()) {
            return Result.failure(IllegalArgumentException("Dilarang membuang kartu A sebelum punya kombinasi jadi."))
        }
        return Result.success(Unit)
    }

    fun calculateRoundScores(
        players: List<PlayerState>,
        currentDirection: Int,
        discardedJokerByPlayerId: String? = null,
        closingCard: Card? = null,
        closerPlayerId: String? = null,
        closingCardSourcePlayerId: String? = null,
        affectedLoserPlayerIdForTurnReverse: String? = null,
        jokerTemplate: Card
    ): RoundEndResult {
        val deltas = mutableMapOf<String, Int>()

        for (p in players) {
            val meldIds = p.melds.flatMap { it.cards }.map { it.id }.toSet()
            val meldPoints = p.melds.sumOf { meld ->
                meld.cards.sumOf { c -> (meld.effectiveRanks[c.id] ?: c.rank).basePoints }
            }
            val leftoverPoints = p.hand
                .filterNot { meldIds.contains(it.id) }
                .sumOf { c -> c.rank.basePoints }

            deltas[p.id] = meldPoints - leftoverPoints
        }

        var reason = "Ronde selesai."
        var winnerId: String? = closerPlayerId

        if (discardedJokerByPlayerId != null) {
            val leftoverPenalty = players.firstOrNull { it.id == discardedJokerByPlayerId }?.let { p ->
                val meldIds = p.melds.flatMap { it.cards }.map { it.id }.toSet()
                p.hand.filterNot { meldIds.contains(it.id) }.sumOf { it.rank.basePoints }
            } ?: 0
            deltas[discardedJokerByPlayerId] = -250 - abs(leftoverPenalty)
            reason = "Pemain membuang kartu Joker (-250 + sisa kartu)."
        } else if (closingCard != null && closerPlayerId != null) {
            val isClosingJoker = isJoker(closingCard, jokerTemplate)
            val multiplierTenX = closingCard.rank.basePoints * 10

            if (closingCardSourcePlayerId != null && closingCardSourcePlayerId != closerPlayerId) {
                deltas[closerPlayerId] = (deltas[closerPlayerId] ?: 0) + multiplierTenX
                val sourcePenalty = if (isClosingJoker) -250 else -multiplierTenX
                deltas[closingCardSourcePlayerId] = (deltas[closingCardSourcePlayerId] ?: 0) + sourcePenalty
                reason = "Menutup menggunakan kartu buangan lawan (10x / Joker -250)."
            } else {
                deltas[closerPlayerId] = (deltas[closerPlayerId] ?: 0) + multiplierTenX
                reason = "Ronde ditutup oleh pemain."
            }
        }

        val nextDirection = if (affectedLoserPlayerIdForTurnReverse != null) {
            -currentDirection
        } else {
            currentDirection
        }

        return RoundEndResult(
            reason = reason,
            winnerId = winnerId,
            turnDirectionNextRound = nextDirection,
            roundScoreDeltas = deltas
        )
    }
}
