package com.bakoel.reminative.engine

object BotTurnExecutor {
    fun isBotPlayer(player: PlayerState?): Boolean {
        return player != null && player.id.startsWith("bot_")
    }

    fun executeSimpleTurn(
        players: List<PlayerState>,
        botPlayerId: String,
        drawPile: List<Card>,
        discardPile: List<DiscardEntry>,
        currentTurnSeat: Int,
        turnDirection: Int,
        jokerTemplate: Card
    ): Result<TurnActionOutcome> {
        val drawResult = GameActionEngine.drawClosedCard(
            players = players,
            activePlayerId = botPlayerId,
            drawPile = drawPile,
            discardPile = discardPile,
            currentTurnSeat = currentTurnSeat,
            turnDirection = turnDirection
        )
        val afterDraw = drawResult.getOrElse { return Result.failure(it) }

        val updatedBot = afterDraw.nextPlayers.firstOrNull { it.id == botPlayerId }
            ?: return Result.failure(IllegalStateException("Bot tidak ditemukan setelah ambil kartu."))

        if (updatedBot.hand.isEmpty()) {
            return Result.success(afterDraw)
        }

        val candidateToDiscard = updatedBot.hand
            .filterNot { RemiRuleEngine.isJoker(it, jokerTemplate) }
            .minByOrNull { it.rank.basePoints }
            ?: updatedBot.hand.minByOrNull { it.rank.basePoints }
            ?: updatedBot.hand.first()

        return GameActionEngine.discardCard(
            players = afterDraw.nextPlayers,
            activePlayerId = botPlayerId,
            cardToDiscard = candidateToDiscard,
            drawPile = afterDraw.nextDrawPile,
            discardPile = afterDraw.nextDiscardPile,
            currentTurnSeat = afterDraw.nextTurnSeat,
            turnDirection = afterDraw.nextTurnDirection,
            jokerTemplate = jokerTemplate
        )
    }
}
