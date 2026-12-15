package com.bakoel.reminative.engine

import kotlin.math.abs

data class TurnActionOutcome(
    val nextPlayers: List<PlayerState>,
    val nextDrawPile: List<Card>,
    val nextDiscardPile: List<DiscardEntry>,
    val nextTurnSeat: Int,
    val nextTurnDirection: Int,
    val roundEnded: Boolean = false,
    val roundEndResult: RoundEndResult? = null,
    val message: String = ""
)

object GameActionEngine {

    fun advanceSeat(currentSeat: Int, playerCount: Int, direction: Int): Int {
        if (playerCount <= 0) return 0
        val step = if (direction >= 0) 1 else -1
        return ((currentSeat + step) % playerCount + playerCount) % playerCount
    }

    fun drawClosedCard(
        players: List<PlayerState>,
        activePlayerId: String,
        drawPile: List<Card>,
        discardPile: List<DiscardEntry>,
        currentTurnSeat: Int,
        turnDirection: Int
    ): Result<TurnActionOutcome> {
        val player = players.firstOrNull { it.id == activePlayerId }
            ?: return Result.failure(IllegalArgumentException("Pemain tidak ditemukan."))
        if (player.seatIndex != currentTurnSeat) {
            return Result.failure(IllegalStateException("Belum giliran pemain ini."))
        }
        if (drawPile.isEmpty()) {
            return Result.failure(IllegalStateException("Kartu tertutup di deck sudah habis."))
        }

        val drawnCard = drawPile.last()
        val remainingDeck = drawPile.dropLast(1)
        val updatedPlayers = players.map {
            if (it.id == activePlayerId) it.copy(hand = it.hand + drawnCard) else it
        }

        return Result.success(
            TurnActionOutcome(
                nextPlayers = updatedPlayers,
                nextDrawPile = remainingDeck,
                nextDiscardPile = discardPile,
                nextTurnSeat = currentTurnSeat,
                nextTurnDirection = turnDirection,
                message = "${player.name} mengambil 1 kartu tertutup."
            )
        )
    }

    fun takeFromDiscardPile(
        players: List<PlayerState>,
        activePlayerId: String,
        drawPile: List<Card>,
        discardPile: List<DiscardEntry>,
        fromIndex: Int,
        handCardsForBottomMeld: List<Card>,
        currentTurnSeat: Int,
        turnDirection: Int,
        jokerTemplate: Card
    ): Result<TurnActionOutcome> {
        val player = players.firstOrNull { it.id == activePlayerId }
            ?: return Result.failure(IllegalArgumentException("Pemain tidak ditemukan."))
        if (player.seatIndex != currentTurnSeat) {
            return Result.failure(IllegalStateException("Belum giliran pemain ini."))
        }
        if (fromIndex !in discardPile.indices) {
            return Result.failure(IllegalArgumentException("Pilihan kartu buangan tidak valid."))
        }
        if (handCardsForBottomMeld.size < 2) {
            return Result.failure(IllegalArgumentException("Aturan 2+1=3: pilih minimal 2 kartu dari tangan."))
        }

        val handIds = player.hand.map { it.id }.toSet()
        if (!handCardsForBottomMeld.all { handIds.contains(it.id) }) {
            return Result.failure(IllegalArgumentException("Kartu kombinasi tidak ada di tangan."))
        }

        val bottomMeld = RemiRuleEngine.canTakeFromDiscardWithBottomMeld(
            discardPile = discardPile,
            fromIndex = fromIndex,
            handCardsUsed = handCardsForBottomMeld,
            jokerTemplate = jokerTemplate
        ) ?: return Result.failure(
            IllegalArgumentException("Kombinasi kartu terbawah buangan + kartu tangan tidak sah.")
        )

        val takenEntries = discardPile.subList(fromIndex, discardPile.size).toList()
        val extraTakenCardsFromAbove = takenEntries.drop(1).map { it.card }
        val remainingDiscard = discardPile.subList(0, fromIndex).toList()

        val usedHandIds = handCardsForBottomMeld.map { it.id }.toSet()
        val updatedHand = player.hand.filterNot { usedHandIds.contains(it.id) } + extraTakenCardsFromAbove
        val updatedMelds = player.melds + bottomMeld

        val updatedPlayers = players.map {
            if (it.id == activePlayerId) it.copy(hand = updatedHand, melds = updatedMelds) else it
        }

        return Result.success(
            TurnActionOutcome(
                nextPlayers = updatedPlayers,
                nextDrawPile = drawPile,
                nextDiscardPile = remainingDiscard,
                nextTurnSeat = currentTurnSeat,
                nextTurnDirection = turnDirection,
                message = "${player.name} mengambil buangan (${takenEntries.size} kartu) dan menurunkan kombinasi."
            )
        )
    }

    fun playMeldFromHand(
        players: List<PlayerState>,
        activePlayerId: String,
        selectedHandCards: List<Card>,
        drawPile: List<Card>,
        discardPile: List<DiscardEntry>,
        currentTurnSeat: Int,
        turnDirection: Int,
        jokerTemplate: Card
    ): Result<TurnActionOutcome> {
        val player = players.firstOrNull { it.id == activePlayerId }
            ?: return Result.failure(IllegalArgumentException("Pemain tidak ditemukan."))
        if (player.seatIndex != currentTurnSeat) {
            return Result.failure(IllegalStateException("Belum giliran pemain ini."))
        }

        val meld = RemiRuleEngine.validateAndBuildMeld(selectedHandCards, jokerTemplate)
            ?: return Result.failure(IllegalArgumentException("Kombinasi tidak sah (minimal 3 kartu berurutan/set As)."))

        val usedIds = selectedHandCards.map { it.id }.toSet()
        val updatedPlayers = players.map {
            if (it.id == activePlayerId) {
                it.copy(
                    hand = it.hand.filterNot { c -> usedIds.contains(c.id) },
                    melds = it.melds + meld
                )
            } else it
        }

        return Result.success(
            TurnActionOutcome(
                nextPlayers = updatedPlayers,
                nextDrawPile = drawPile,
                nextDiscardPile = discardPile,
                nextTurnSeat = currentTurnSeat,
                nextTurnDirection = turnDirection,
                message = "${player.name} meletakkan kombinasi ke meja."
            )
        )
    }

    fun discardCard(
        players: List<PlayerState>,
        activePlayerId: String,
        cardToDiscard: Card,
        drawPile: List<Card>,
        discardPile: List<DiscardEntry>,
        currentTurnSeat: Int,
        turnDirection: Int,
        jokerTemplate: Card,
        closingTargetPlayerId: String? = null,
        closingCardSourcePlayerId: String? = null
    ): Result<TurnActionOutcome> {
        val player = players.firstOrNull { it.id == activePlayerId }
            ?: return Result.failure(IllegalArgumentException("Pemain tidak ditemukan."))
        if (player.seatIndex != currentTurnSeat) {
            return Result.failure(IllegalStateException("Belum giliran pemain ini."))
        }

        val canDiscard = RemiRuleEngine.canDiscardCard(cardToDiscard, player, jokerTemplate)
        if (canDiscard.isFailure) {
            return Result.failure(canDiscard.exceptionOrNull()!!)
        }

        val isDiscardedJoker = RemiRuleEngine.isJoker(cardToDiscard, jokerTemplate)
        val remainingHand = player.hand.filterNot { it.id == cardToDiscard.id }
        val updatedDiscard = discardPile + DiscardEntry(card = cardToDiscard, discardedByPlayerId = activePlayerId)

        val updatedPlayers = players.map {
            if (it.id == activePlayerId) it.copy(hand = remainingHand) else it
        }

        if (isDiscardedJoker) {
            val result = RemiRuleEngine.calculateRoundScores(
                players = updatedPlayers,
                currentDirection = turnDirection,
                discardedJokerByPlayerId = activePlayerId,
                jokerTemplate = jokerTemplate
            )
            val playersWithScores = applyScoreDeltas(updatedPlayers, result.roundScoreDeltas)
            return Result.success(
                TurnActionOutcome(
                    nextPlayers = playersWithScores,
                    nextDrawPile = drawPile,
                    nextDiscardPile = updatedDiscard,
                    nextTurnSeat = currentTurnSeat,
                    nextTurnDirection = result.turnDirectionNextRound,
                    roundEnded = true,
                    roundEndResult = result,
                    message = "${player.name} membuang kartu JOKER! Ronde selesai."
                )
            )
        }

        if (remainingHand.isEmpty()) {
            val result = RemiRuleEngine.calculateRoundScores(
                players = updatedPlayers,
                currentDirection = turnDirection,
                closingCard = cardToDiscard,
                closerPlayerId = activePlayerId,
                closingCardSourcePlayerId = closingCardSourcePlayerId,
                affectedLoserPlayerIdForTurnReverse = closingTargetPlayerId,
                jokerTemplate = jokerTemplate
            )
            val playersWithScores = applyScoreDeltas(updatedPlayers, result.roundScoreDeltas)
            return Result.success(
                TurnActionOutcome(
                    nextPlayers = playersWithScores,
                    nextDrawPile = drawPile,
                    nextDiscardPile = updatedDiscard,
                    nextTurnSeat = currentTurnSeat,
                    nextTurnDirection = result.turnDirectionNextRound,
                    roundEnded = true,
                    roundEndResult = result,
                    message = "${player.name} menutup ronde!"
                )
            )
        }

        val nextSeat = advanceSeat(currentTurnSeat, players.size, turnDirection)
        return Result.success(
            TurnActionOutcome(
                nextPlayers = updatedPlayers,
                nextDrawPile = drawPile,
                nextDiscardPile = updatedDiscard,
                nextTurnSeat = nextSeat,
                nextTurnDirection = turnDirection,
                roundEnded = false,
                message = "${player.name} membuang ${cardToDiscard.rank.label}${cardToDiscard.suit.symbol}."
            )
        )
    }

    private fun applyScoreDeltas(
        players: List<PlayerState>,
        deltas: Map<String, Int>
    ): List<PlayerState> {
        return players.map { p ->
            val delta = deltas[p.id] ?: 0
            p.copy(score = p.score + delta)
        }
    }
}
