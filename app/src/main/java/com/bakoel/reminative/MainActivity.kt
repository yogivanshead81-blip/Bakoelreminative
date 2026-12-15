package com.bakoel.reminative

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bakoel.reminative.data.RoomRepository
import com.bakoel.reminative.data.RoomSnapshot
import com.bakoel.reminative.engine.BotTurnExecutor
import kotlinx.coroutines.delay
import com.bakoel.reminative.engine.Card
import com.bakoel.reminative.engine.DiscardEntry
import com.bakoel.reminative.engine.GameActionEngine
import com.bakoel.reminative.engine.PlayerState
import com.bakoel.reminative.engine.Suit
import com.google.firebase.database.FirebaseDatabase
import kotlinx.coroutines.launch
import java.util.UUID

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repository = RoomRepository(FirebaseDatabase.getInstance())
        val localPlayerId = UUID.randomUUID().toString().take(8)

        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    RemiAppRoot(
                        repository = repository,
                        localPlayerId = localPlayerId
                    )
                }
            }
        }
    }
}

@Composable
fun RemiAppRoot(
    repository: RoomRepository,
    localPlayerId: String
) {
    val scope = rememberCoroutineScope()
    var playerName by remember { mutableStateOf("bakoel") }
    var joinCodeInput by remember { mutableStateOf("") }
    var activeRoomCode by remember { mutableStateOf<String?>(null) }
    var roomState by remember { mutableStateOf<RoomSnapshot?>(null) }
    var statusBanner by remember { mutableStateOf("Siap bermain Remi Native Mabar.") }
    var selectedHandCardIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedDiscardStartIndex by remember { mutableStateOf<Int?>(null) }
    var closingTargetPlayerId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(activeRoomCode) {
        val code = activeRoomCode ?: return@LaunchedEffect
        repository.observeRoom(code).collect { snapshot ->
            roomState = snapshot
        }
    }

    var isExecutingBotTurn by remember { mutableStateOf(false) }
    LaunchedEffect(
        roomState?.status,
        roomState?.currentTurnSeat,
        roomState?.roundNumber,
        roomState?.discardPile?.size
    ) {
        val room = roomState ?: return@LaunchedEffect
        val code = activeRoomCode ?: return@LaunchedEffect
        if (room.status != "PLAYING") return@LaunchedEffect
        if (room.hostId != localPlayerId) return@LaunchedEffect
        if (isExecutingBotTurn) return@LaunchedEffect

        val activePlayer = room.players.firstOrNull { it.seatIndex == room.currentTurnSeat }
        if (activePlayer == null || !BotTurnExecutor.isBotPlayer(activePlayer)) return@LaunchedEffect
        val botPlayer = activePlayer

        val joker = room.jokerTemplate ?: return@LaunchedEffect
        isExecutingBotTurn = true
        try {
            delay(750L)
            val turnRes = BotTurnExecutor.executeSimpleTurn(
                players = room.players,
                botPlayerId = botPlayer.id,
                drawPile = room.drawPile,
                discardPile = room.discardPile,
                currentTurnSeat = room.currentTurnSeat,
                turnDirection = room.turnDirection,
                jokerTemplate = joker
            )
            turnRes.onSuccess { outcome ->
                repository.applyTurnOutcome(code, outcome).onSuccess {
                    statusBanner = if (outcome.roundEnded) {
                        "Ronde selesai! Giliran ${botPlayer.name} menutup ronde."
                    } else {
                        "${botPlayer.name} selesai bermain."
                    }
                }.onFailure { err ->
                    statusBanner = "Gagal sinkron giliran bot: ${err.message}"
                }
            }.onFailure { err ->
                statusBanner = "Error giliran bot: ${err.message}"
            }
        } finally {
            isExecutingBotTurn = false
        }
    }
    }


    val currentRoom = roomState
    if (activeRoomCode == null || currentRoom == null) {
        LobbyScreen(
            playerName = playerName,
            onNameChange = { playerName = it },
            joinCodeInput = joinCodeInput,
            onJoinCodeChange = { joinCodeInput = it.filter { ch -> ch.isDigit() }.take(4) },
            statusBanner = statusBanner,
            onCreateRoom = {
                val cleanName = playerName.trim().ifEmpty { "Pemain" }
                scope.launch {
                    val res = repository.createRoom(localPlayerId, cleanName)
                    res.onSuccess { code ->
                        activeRoomCode = code
                        statusBanner = "Room $code dibuat. Bagikan kode ke teman."
                    }.onFailure { err ->
                        statusBanner = "Gagal buat room: ${err.message}"
                    }
                }
            },
            onJoinRoom = {
                val code = joinCodeInput.trim()
                val cleanName = playerName.trim().ifEmpty { "Pemain" }
                if (code.length != 4) {
                    statusBanner = "Masukkan kode room 4 digit."
                    return@LobbyScreen
                }
                scope.launch {
                    val res = repository.joinRoom(code, localPlayerId, cleanName)
                    res.onSuccess {
                        activeRoomCode = code
                        statusBanner = "Bergabung ke room $code."
                    }.onFailure { err ->
                        statusBanner = "Gagal gabung room: ${err.message}"
                    }
                }
            }
        )
    } else if (currentRoom.status == "LOBBY") {
        RoomWaitingScreen(
            room = currentRoom,
            localPlayerId = localPlayerId,
            statusBanner = statusBanner,
            onAddBot = {
                    scope.launch {
                        val code = activeRoomCode ?: return@launch
                        val res = repository.addBotPlayer(code)
                        res.onSuccess {
                            statusBanner = "Bot ditambahkan ke room $code."
                        }.onFailure { err ->
                            statusBanner = "Gagal tambah bot: ${err.message}"
                        }
                    }
                },
                onStartGame = {
                scope.launch {
                    val res = repository.startNewRound(currentRoom.roomCode)
                    res.onFailure { err ->
                        statusBanner = "Tidak bisa mulai ronde: ${err.message}"
                    }
                }
            },
            onLeaveRoom = {
                activeRoomCode = null
                roomState = null
            }
        )
    } else {
        TableScreen(
            room = currentRoom,
            localPlayerId = localPlayerId,
            statusBanner = statusBanner,
            selectedHandCardIds = selectedHandCardIds,
            onToggleHandCard = { cardId ->
                selectedHandCardIds = if (selectedHandCardIds.contains(cardId)) {
                    selectedHandCardIds - cardId
                } else {
                    selectedHandCardIds + cardId
                }
            },
            selectedDiscardStartIndex = selectedDiscardStartIndex,
            onSelectDiscardIndex = { idx ->
                selectedDiscardStartIndex = if (selectedDiscardStartIndex == idx) null else idx
            },
            closingTargetPlayerId = closingTargetPlayerId,
            onSelectClosingTarget = { targetId ->
                closingTargetPlayerId = if (closingTargetPlayerId == targetId) null else targetId
            },
            onDrawClosed = {
                val joker = currentRoom.jokerTemplate ?: return@TableScreen
                val outcome = GameActionEngine.drawClosedCard(
                    players = currentRoom.players,
                    activePlayerId = localPlayerId,
                    drawPile = currentRoom.drawPile,
                    discardPile = currentRoom.discardPile,
                    currentTurnSeat = currentRoom.currentTurnSeat,
                    turnDirection = currentRoom.turnDirection
                )
                outcome.onSuccess { res ->
                    statusBanner = res.message
                    syncRoomState(currentRoom.roomCode, res.nextPlayers, res.nextDrawPile, res.nextDiscardPile, res.nextTurnSeat, res.nextTurnDirection, if (res.roundEnded) "ROUND_END" else "PLAYING", joker)
                }.onFailure { err ->
                    statusBanner = err.message ?: "Aksi gagal."
                }
            },
            onTakeDiscard = {
                val joker = currentRoom.jokerTemplate ?: return@TableScreen
                val fromIdx = selectedDiscardStartIndex
                if (fromIdx == null) {
                    statusBanner = "Pilih kartu buangan (mulai dari kartu terbawah yang ingin diambil) terlebih dahulu."
                    return@TableScreen
                }
                val me = currentRoom.players.firstOrNull { it.id == localPlayerId } ?: return@TableScreen
                val handCardsChosen = me.hand.filter { selectedHandCardIds.contains(it.id) }
                val outcome = GameActionEngine.takeFromDiscardPile(
                    players = currentRoom.players,
                    activePlayerId = localPlayerId,
                    drawPile = currentRoom.drawPile,
                    discardPile = currentRoom.discardPile,
                    fromIndex = fromIdx,
                    handCardsForBottomMeld = handCardsChosen,
                    currentTurnSeat = currentRoom.currentTurnSeat,
                    turnDirection = currentRoom.turnDirection,
                    jokerTemplate = joker
                )
                outcome.onSuccess { res ->
                    selectedHandCardIds = emptySet()
                    selectedDiscardStartIndex = null
                    statusBanner = res.message
                    syncRoomState(currentRoom.roomCode, res.nextPlayers, res.nextDrawPile, res.nextDiscardPile, res.nextTurnSeat, res.nextTurnDirection, if (res.roundEnded) "ROUND_END" else "PLAYING", joker)
                }.onFailure { err ->
                    statusBanner = err.message ?: "Gagal ambil buangan."
                }
            },
            onPlayMeld = {
                val joker = currentRoom.jokerTemplate ?: return@TableScreen
                val me = currentRoom.players.firstOrNull { it.id == localPlayerId } ?: return@TableScreen
                val chosenCards = me.hand.filter { selectedHandCardIds.contains(it.id) }
                val outcome = GameActionEngine.playMeldFromHand(
                    players = currentRoom.players,
                    activePlayerId = localPlayerId,
                    selectedHandCards = chosenCards,
                    drawPile = currentRoom.drawPile,
                    discardPile = currentRoom.discardPile,
                    currentTurnSeat = currentRoom.currentTurnSeat,
                    turnDirection = currentRoom.turnDirection,
                    jokerTemplate = joker
                )
                outcome.onSuccess { res ->
                    selectedHandCardIds = emptySet()
                    statusBanner = res.message
                    syncRoomState(currentRoom.roomCode, res.nextPlayers, res.nextDrawPile, res.nextDiscardPile, res.nextTurnSeat, res.nextTurnDirection, if (res.roundEnded) "ROUND_END" else "PLAYING", joker)
                }.onFailure { err ->
                    statusBanner = err.message ?: "Kombinasi tidak sah."
                }
            },
            onDiscardSelected = {
                val joker = currentRoom.jokerTemplate ?: return@TableScreen
                if (selectedHandCardIds.size != 1) {
                    statusBanner = "Pilih tepat 1 kartu di tangan untuk dibuang."
                    return@TableScreen
                }
                val me = currentRoom.players.firstOrNull { it.id == localPlayerId } ?: return@TableScreen
                val cardToDrop = me.hand.firstOrNull { it.id == selectedHandCardIds.first() } ?: return@TableScreen
                val topDiscardSourceId = currentRoom.discardPile.lastOrNull()?.discardedByPlayerId

                val outcome = GameActionEngine.discardCard(
                    players = currentRoom.players,
                    activePlayerId = localPlayerId,
                    cardToDiscard = cardToDrop,
                    drawPile = currentRoom.drawPile,
                    discardPile = currentRoom.discardPile,
                    currentTurnSeat = currentRoom.currentTurnSeat,
                    turnDirection = currentRoom.turnDirection,
                    jokerTemplate = joker,
                    closingTargetPlayerId = closingTargetPlayerId,
                    closingCardSourcePlayerId = topDiscardSourceId
                )
                outcome.onSuccess { res ->
                    selectedHandCardIds = emptySet()
                    selectedDiscardStartIndex = null
                    closingTargetPlayerId = null
                    statusBanner = res.roundEndResult?.reason ?: res.message
                    syncRoomState(currentRoom.roomCode, res.nextPlayers, res.nextDrawPile, res.nextDiscardPile, res.nextTurnSeat, res.nextTurnDirection, if (res.roundEnded) "ROUND_END" else "PLAYING", joker)
                }.onFailure { err ->
                    statusBanner = err.message ?: "Tidak bisa membuang kartu."
                }
            },
            onNextRound = {
                scope.launch {
                    repository.startNewRound(currentRoom.roomCode)
                }
            }
        )
    }
}

private fun syncRoomState(
    roomCode: String,
    players: List<PlayerState>,
    drawPile: List<Card>,
    discardPile: List<DiscardEntry>,
    turnSeat: Int,
    turnDirection: Int,
    status: String,
    jokerTemplate: Card
) {
    val ref = FirebaseDatabase.getInstance().getReference("remi_rooms").child(roomCode)
    val playersMap = players.associate { p ->
        p.id to mapOf(
            "id" to p.id,
            "name" to p.name,
            "seatIndex" to p.seatIndex,
            "score" to p.score,
            "hand" to p.hand.map { mapOf("id" to it.id, "rank" to it.rank.name, "suit" to it.suit.name) },
            "melds" to p.melds.map { m ->
                mapOf(
                    "cards" to m.cards.map { mapOf("id" to it.id, "rank" to it.rank.name, "suit" to it.suit.name) },
                    "effectiveRanks" to m.effectiveRanks.mapValues { it.value.name }
                )
            }
        )
    }
    val updates = mapOf<String, Any>(
        "status" to status,
        "turnDirection" to turnDirection,
        "currentTurnSeat" to turnSeat,
        "jokerTemplate" to mapOf("id" to jokerTemplate.id, "rank" to jokerTemplate.rank.name, "suit" to jokerTemplate.suit.name),
        "drawPile" to drawPile.map { mapOf("id" to it.id, "rank" to it.rank.name, "suit" to it.suit.name) },
        "discardPile" to discardPile.map {
            mapOf(
                "card" to mapOf("id" to it.card.id, "rank" to it.card.rank.name, "suit" to it.card.suit.name),
                "discardedByPlayerId" to it.discardedByPlayerId
            )
        },
        "players" to playersMap
    )
    ref.updateChildren(updates)
}

@Composable
private fun LobbyScreen(
    playerName: String,
    onNameChange: (String) -> Unit,
    joinCodeInput: String,
    onJoinCodeChange: (String) -> Unit,
    statusBanner: String,
    onCreateRoom: () -> Unit,
    onJoinRoom: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text("Remi Native Mabar", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(statusBanner, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(20.dp))

        OutlinedTextField(
            value = playerName,
            onValueChange = onNameChange,
            label = { Text("Nama Pemain") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))

        Button(
            onClick = onCreateRoom,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Buat Room (Kode 4 Digit)")
        }

        Spacer(Modifier.height(24.dp))

        OutlinedTextField(
            value = joinCodeInput,
            onValueChange = onJoinCodeChange,
            label = { Text("Kode Room (4 Digit)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))

        OutlinedButton(
            onClick = onJoinRoom,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Gabung Room")
        }
    }
}

@Composable
private fun RoomWaitingScreen(
    room: RoomSnapshot,
    localPlayerId: String,
    statusBanner: String,
    onAddBot: () -> Unit,
    onStartGame: () -> Unit,
    onLeaveRoom: () -> Unit
) {
    val isHost = room.hostId == localPlayerId
    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp)
    ) {
        Text("Room Kode: ${room.roomCode}", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text("Jumlah Pemain: ${room.players.size} / 10")
        Spacer(Modifier.height(6.dp))
        Text(statusBanner, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(16.dp))

        LazyColumn(modifier = Modifier.weight(1f)) {
            itemsIndexed(room.players) { index, player ->
                Card(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("${index + 1}. ${player.name}", fontWeight = FontWeight.SemiBold)
                        Text(if (player.id == room.hostId) "Host" else "Pemain")
                    }
                }
            }
        }

        if (isHost) {
            OutlinedButton(
                onClick = onAddBot,
                enabled = room.players.size < 10,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Tambah Bot")
            }
            Spacer(modifier = Modifier.height(8.dp))
            Button(
                onClick = onStartGame,
                enabled = room.players.size in 2..10,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Mulai Ronde")
            }
            Spacer(Modifier.height(8.dp))
        }

        OutlinedButton(
            onClick = onLeaveRoom,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Keluar Room")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TableScreen(
    room: RoomSnapshot,
    localPlayerId: String,
    statusBanner: String,
    selectedHandCardIds: Set<String>,
    onToggleHandCard: (String) -> Unit,
    selectedDiscardStartIndex: Int?,
    onSelectDiscardIndex: (Int) -> Unit,
    closingTargetPlayerId: String?,
    onSelectClosingTarget: (String) -> Unit,
    onDrawClosed: () -> Unit,
    onTakeDiscard: () -> Unit,
    onPlayMeld: () -> Unit,
    onDiscardSelected: () -> Unit,
    onNextRound: () -> Unit
) {
    val me = room.players.firstOrNull { it.id == localPlayerId }
    val activePlayer = room.players.firstOrNull { it.seatIndex == room.currentTurnSeat }
    val isMyTurn = activePlayer?.id == localPlayerId
    val directionText = if (room.turnDirection >= 0) "Searah" else "Berbalik"

    Column(
        modifier = Modifier.fillMaxSize().padding(12.dp)
    ) {
        Text("Room ${room.roomCode} • Arah: $directionText", fontWeight = FontWeight.Bold)
        Text("Giliran: ${activePlayer?.name ?: "-"}${if (isMyTurn) " (Giliranmu)" else ""}")
        Text(statusBanner, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))

        // Skor pemain
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(room.players) { _, p ->
                val isSelectedTarget = closingTargetPlayerId == p.id
                Card(
                    border = if (isSelectedTarget) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                    modifier = Modifier.clickable {
                        if (p.id != localPlayerId) onSelectClosingTarget(p.id)
                    }
                ) {
                    Column(modifier = Modifier.padding(8.dp)) {
                        Text(p.name, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Text("Skor: ${p.score}", fontSize = 12.sp)
                        Text("Kartu: ${p.hand.size} | Set: ${p.melds.size}", fontSize = 11.sp)
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Deck tertutup + Joker contoh
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(
                modifier = Modifier.size(width = 88.dp, height = 116.dp).clickable { onDrawClosed() },
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E3A5F))
            ) {
                Box(modifier = Modifier.fillMaxSize().padding(8.dp), contentAlignment = Alignment.Center) {
                    Text(
                        "DECK\n(${room.drawPile.size})",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
            }

            Column {
                Text("Contoh Joker (duplikasi):", fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                room.jokerTemplate?.let { joker ->
                    PlayingCardView(card = joker, selected = false, onClick = {})
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Tumpukan buangan terbuka
        Text("Buangan Terbuka (ketuk kartu ke-N untuk ambil 2+1=3):", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        LazyRow(
            contentPadding = PaddingValues(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            itemsIndexed(room.discardPile) { idx, entry ->
                val isChosen = selectedDiscardStartIndex != null && idx >= selectedDiscardStartIndex
                PlayingCardView(
                    card = entry.card,
                    selected = isChosen,
                    onClick = { onSelectDiscardIndex(idx) }
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        // Kombinasi yang sudah turun di meja milik pemain
        if (me != null && me.melds.isNotEmpty()) {
            Text("Kombinasi Mejamu (${me.melds.size}):", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            me.melds.forEach { meld ->
                val label = meld.cards.joinToString(" ") { "${it.rank.label}${it.suit.symbol}" }
                Text("• $label", fontSize = 12.sp)
            }
            Spacer(Modifier.height(6.dp))
        }

        // Kartu di tangan
        Text("Kartu di Tangan (${me?.hand?.size ?: 0}):", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        FlowRow(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            me?.hand?.forEach { card ->
                PlayingCardView(
                    card = card,
                    selected = selectedHandCardIds.contains(card.id),
                    onClick = { onToggleHandCard(card.id) }
                )
            }
        }

        // Tombol aksi
        if (room.status == "ROUND_END") {
            Button(
                onClick = onNextRound,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Lanjut Ronde Berikutnya")
            }
        } else {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Button(onClick = onDrawClosed, enabled = isMyTurn) {
                    Text("Ambil Deck")
                }
                Button(onClick = onTakeDiscard, enabled = isMyTurn) {
                    Text("Ambil Buangan (2+1)")
                }
                OutlinedButton(onClick = onPlayMeld, enabled = isMyTurn) {
                    Text("Turun Set")
                }
                Button(onClick = onDiscardSelected, enabled = isMyTurn) {
                    Text("Buang Kartu")
                }
            }
        }
    }
}

@Composable
private fun PlayingCardView(
    card: Card,
    selected: Boolean,
    onClick: () -> Unit
) {
    val isRed = card.suit == Suit.HEARTS || card.suit == Suit.DIAMONDS
    val suitColor = if (isRed) Color(0xFFC62828) else Color(0xFF1C1C1C)

    Card(
        border = BorderStroke(
            width = if (selected) 2.5.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else Color.Gray
        ),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        modifier = Modifier.width(64.dp).height(88.dp).clickable { onClick() }
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(6.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Text(card.rank.label, color = suitColor, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(card.suit.symbol, color = suitColor, fontSize = 22.sp)
            }
            Spacer(Modifier.width(1.dp))
        }
    }
}
