package com.kakaomediabackup.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kakaomediabackup.automation.AutomationRuntimeController
import com.kakaomediabackup.data.AutomationStage
import com.kakaomediabackup.ui.components.BackupDangerButton
import com.kakaomediabackup.ui.components.BackupPrimaryButton
import com.kakaomediabackup.ui.components.BackupSecondaryButton
import com.kakaomediabackup.ui.components.SeniorCard
import com.kakaomediabackup.ui.theme.BackupDesign

private val Big = 22.sp
private val Body = 19.sp
private val Line = 28.sp

/** 이어서 하기 전에 보여 주는 안내 (중복 저장 방지) */
const val DRAWER_RESUME_HINT =
    "이어서 하기 전에: 카카오톡 '사진/동영상' 화면에서 아직 저장 안 된 사진이 화면 맨 위에 오도록 손가락으로 올려 두세요. " +
        "그래야 이미 저장한 사진을 또 저장하지 않아요."

const val GOOGLE_PHOTOS_STORAGE_WARNING =
    "주의: 구글 계정 무료 저장 공간은 15GB이고 지메일·구글 드라이브와 함께 써요. 사진이 많으면 공간이 모자라 백업이 멈출 수 있어요."

@Composable
private fun ScreenColumn(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BackupDesign.Background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = BackupDesign.adaptiveHorizontalPadding(), vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) { content() }
}

@Composable
private fun Title(text: String, sub: String? = null) {
    Text(text, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, color = BackupDesign.TextPrimary, lineHeight = 38.sp)
    if (sub != null) Text(sub, fontSize = Body, color = BackupDesign.TextSecondary, lineHeight = Line)
}

@Composable
private fun StepCard(
    number: Int,
    title: String,
    description: String,
    done: Boolean,
    content: (@Composable () -> Unit)? = null
) {
    SeniorCard(
        containerColor = if (done) BackupDesign.SuccessContainer else BackupDesign.Surface,
        borderColor = if (done) BackupDesign.Success else BackupDesign.Border
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .background(if (done) BackupDesign.Success else BackupDesign.Primary, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (done) "✓" else number.toString(),
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (done) Color.White else BackupDesign.OnPrimary
                )
            }
            Spacer(Modifier.width(14.dp))
            Text(title, fontSize = Big, fontWeight = FontWeight.Bold, color = BackupDesign.TextPrimary, lineHeight = 30.sp)
        }
        Spacer(Modifier.height(10.dp))
        Text(description, fontSize = Body, lineHeight = Line, color = BackupDesign.TextPrimary)
        if (done) {
            Spacer(Modifier.height(6.dp))
            Text("다 됐어요", fontSize = Body, fontWeight = FontWeight.Bold, color = BackupDesign.Success)
        }
        if (content != null) {
            Spacer(Modifier.height(14.dp))
            content()
        }
    }
}

@Composable
private fun NumberLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = Body, color = BackupDesign.TextSecondary, modifier = Modifier.weight(1f))
        Text(value, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, color = BackupDesign.TextPrimary, textAlign = TextAlign.End)
    }
}

// =================================================================================================
// 첫 화면
// =================================================================================================

@Composable
fun DrawerHomeScreen(
    isAccessibilityEnabled: Boolean,
    hasAllFilesAccess: Boolean,
    folderName: String,
    session: AutomationRuntimeController.AutomationSessionState,
    onOpenAccessibility: () -> Unit,
    onOpenAllFilesAccess: () -> Unit,
    onStart: () -> Unit,
    onResume: () -> Unit,
    onOpenProgress: () -> Unit,
    onOpenComplete: () -> Unit,
    onOpenGooglePhotos: () -> Unit,
    onChangeFolderName: (String) -> Unit
) {
    var showFolderDialog by remember { mutableStateOf(false) }
    val hasSession = session.activeJobId != null
    val unfinished = hasSession && !session.drawerFinished

    ScreenColumn {
        Title("카톡 사진 한 번에 저장", "카카오톡 '사진/동영상' 화면의 사진을 300장씩 자동으로 휴대폰에 저장해요. 아래 순서대로 해 주세요.")

        if (unfinished) {
            SeniorCard(containerColor = BackupDesign.WarningContainer, borderColor = BackupDesign.Primary) {
                Text(
                    if (session.isUserArmed) "지금 저장하고 있어요" else "지난번 저장이 멈춰 있어요",
                    fontSize = Big, fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(8.dp))
                Text("지금까지 저장 요청 ${session.drawerRequestedCount}개", fontSize = Body)
                Spacer(Modifier.height(12.dp))
                BackupPrimaryButton(text = "진행 상황 보기", onClick = onOpenProgress)
            }
        } else if (hasSession && session.drawerFinished) {
            BackupSecondaryButton(text = "지난번 결과 보기", onClick = onOpenComplete)
        }

        StepCard(
            1, "접근성 켜기",
            "이 앱이 카카오톡 화면을 대신 눌러 줄 수 있게 하는 설정이에요. 버튼을 누르고 '설치된 앱' → '사진·동영상 자동 백업 도우미' → 스위치를 켜 주세요.",
            done = isAccessibilityEnabled
        ) {
            if (!isAccessibilityEnabled) BackupPrimaryButton(text = "접근성 켜러 가기", onClick = onOpenAccessibility)
        }

        StepCard(
            2, "모든 파일 접근 켜기",
            "저장된 사진을 '사진/$folderName' 폴더로 옮기는 데 필요해요. 버튼을 누르고 '모든 파일 접근 허용' 스위치를 켜 주세요. 안 켜도 저장은 되지만 폴더로 옮기지는 못해요.",
            done = hasAllFilesAccess
        ) {
            if (!hasAllFilesAccess) BackupPrimaryButton(text = "파일 접근 켜러 가기", onClick = onOpenAllFilesAccess)
        }

        StepCard(
            3, "백업 시작 누르기",
            "아래 노란 버튼을 누르면 카카오톡이 열려요.",
            done = false
        ) {
            BackupPrimaryButton(
                text = if (unfinished) "처음부터 새로 시작" else "백업 시작",
                enabled = isAccessibilityEnabled,
                onClick = onStart
            )
            if (unfinished) {
                Spacer(Modifier.height(10.dp))
                Text(DRAWER_RESUME_HINT, fontSize = Body, lineHeight = Line, color = BackupDesign.TextSecondary)
                Spacer(Modifier.height(10.dp))
                BackupSecondaryButton(text = "이어서 하기", enabled = isAccessibilityEnabled, onClick = onResume)
            }
        }

        StepCard(
            4, "카카오톡에서 '사진/동영상' 화면 열기",
            "카카오톡에서 사진/동영상 전체 화면(위쪽에 '8,286개 / 20.42 GB'처럼 개수와 용량이 보이는 화면)을 직접 열어 주세요. 처음이면 맨 위까지 올려 두세요. 그 화면이 열리기 전까지 앱은 아무것도 누르지 않아요.",
            done = false
        )

        StepCard(
            5, "휴대폰을 두고 기다리기",
            "앱이 사진을 300장씩 골라서 카카오톡 저장 버튼을 눌러요. 끝날 때까지 휴대폰을 만지지 말고 충전기에 꽂아 두세요. 멈추고 싶으면 이 앱을 열어 '잠시 멈춤'을 누르세요.",
            done = false
        )

        StepCard(
            6, "구글 포토 백업 켜기",
            "다 끝나면 구글 포토 앱에서 '$folderName' 폴더의 백업을 한 번만 켜 주세요. 그러면 구글 포토가 알아서 올려요.\n\n" +
                GOOGLE_PHOTOS_GUIDE.replace("{folder}", folderName),
            done = false
        ) {
            BackupSecondaryButton(text = "구글 포토 열기", onClick = onOpenGooglePhotos)
        }

        SeniorCard {
            Text("저장 폴더", fontSize = Big, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text("휴대폰 › 사진(Pictures) › $folderName", fontSize = Body)
            Spacer(Modifier.height(12.dp))
            BackupSecondaryButton(text = "폴더 이름 바꾸기", onClick = { showFolderDialog = true })
        }
        Spacer(Modifier.height(24.dp))
    }

    if (showFolderDialog) {
        var text by remember { mutableStateOf(folderName) }
        AlertDialog(
            onDismissRequest = { showFolderDialog = false },
            title = { Text("폴더 이름", fontSize = Big, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(40) },
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 20.sp)
                )
            },
            confirmButton = {
                BackupPrimaryButton(text = "저장", onClick = {
                    onChangeFolderName(text)
                    showFolderDialog = false
                })
            },
            dismissButton = {
                BackupSecondaryButton(text = "취소", onClick = { showFolderDialog = false })
            }
        )
    }
}

const val GOOGLE_PHOTOS_GUIDE =
    "① 구글 포토 앱을 열어요.\n" +
        "② 아래쪽 '컬렉션'을 눌러요. (예전 앱은 '라이브러리')\n" +
        "③ '이 기기'(또는 '기기의 사진')를 눌러요.\n" +
        "④ '{folder}' 폴더를 눌러요.\n" +
        "⑤ 위쪽 '백업' 스위치를 켜요."

// =================================================================================================
// 진행 화면
// =================================================================================================

@Composable
fun DrawerProgressScreen(
    session: AutomationRuntimeController.AutomationSessionState,
    hasAllFilesAccess: Boolean,
    isMoving: Boolean,
    onGoKakao: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onFinish: () -> Unit,
    onOpenAllFilesAccess: () -> Unit,
    onHome: () -> Unit
) {
    val stopped = session.stage == AutomationStage.STOPPED_BY_SAFETY
    val paused = !session.isUserArmed && !session.drawerFinished && !stopped || session.isPaused
    val running = session.isUserArmed && !session.isPaused

    ScreenColumn {
        Title(
            when {
                stopped -> "저장이 멈췄어요"
                paused -> "잠시 멈춤"
                else -> "저장하고 있어요"
            }
        )

        SeniorCard {
            Text(session.stage.koreanDescription, fontSize = Big, fontWeight = FontWeight.Bold, lineHeight = 30.sp)
            session.drawerStatusText?.takeIf { running }?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, fontSize = Body, lineHeight = Line, color = BackupDesign.TextSecondary)
            }
            if (running) {
                Spacer(Modifier.height(14.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(8.dp))
            }
        }

        SeniorCard {
            val total = session.drawerTotalCount
            NumberLine("카카오톡 저장 요청", "${session.drawerRequestedCount}개" + (total?.let { " / $it" } ?: ""))
            if (total != null && total > 0) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { (session.drawerRequestedCount.toFloat() / total).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(10.dp),
                    color = BackupDesign.Success
                )
            }
            Spacer(Modifier.height(12.dp))
            NumberLine("지금 고른 사진", "${session.drawerBatchSelected} / ${session.maxBatchSize}")
            Spacer(Modifier.height(12.dp))
            NumberLine("폴더로 옮긴 사진", "${session.drawerMovedCount}개")
            if (session.drawerMoveFailedCount > 0) {
                Spacer(Modifier.height(8.dp))
                NumberLine("옮기지 못한 사진", "${session.drawerMoveFailedCount}개")
            }
            NumberLine("끝낸 묶음", "${session.drawerBatchesDone}번")
        }

        if (!hasAllFilesAccess) {
            SeniorCard(containerColor = BackupDesign.WarningContainer, borderColor = BackupDesign.Primary) {
                Text("'모든 파일 접근'이 꺼져 있어요", fontSize = Big, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text("사진은 카카오톡 기본 폴더에 저장되고, 백업 폴더로는 옮기지 못해요.", fontSize = Body, lineHeight = Line)
                Spacer(Modifier.height(12.dp))
                BackupPrimaryButton(text = "파일 접근 켜러 가기", onClick = onOpenAllFilesAccess)
            }
        }

        if (stopped) {
            SeniorCard(containerColor = BackupDesign.ErrorContainer, borderColor = BackupDesign.Error) {
                Text("멈춘 이유", fontSize = Big, fontWeight = FontWeight.Bold, color = BackupDesign.Error)
                Spacer(Modifier.height(6.dp))
                Text(session.safetyHaltMessage ?: "알 수 없는 이유로 멈췄어요.", fontSize = Body, lineHeight = Line)
                session.drawerLastDumpPath?.let {
                    Spacer(Modifier.height(10.dp))
                    Text("진단 기록: $it", fontSize = 16.sp, color = BackupDesign.TextSecondary)
                }
                session.drawerStopTag?.let {
                    Text("코드: $it", fontSize = 16.sp, color = BackupDesign.TextSecondary)
                }
            }
        }

        if (stopped || paused) {
            SeniorCard(containerColor = BackupDesign.WarningContainer, borderColor = BackupDesign.Primary) {
                Text(DRAWER_RESUME_HINT, fontSize = Body, lineHeight = Line, fontWeight = FontWeight.Medium)
            }
            BackupPrimaryButton(text = "이어서 하기", onClick = onResume)
            BackupSecondaryButton(text = if (isMoving) "옮기는 중…" else "그만하고 정리하기", enabled = !isMoving, onClick = onFinish)
        }

        if (running) {
            BackupPrimaryButton(text = "카카오톡으로 가기", onClick = onGoKakao)
            BackupDangerButton(text = "잠시 멈춤", onClick = onPause)
        }

        BackupSecondaryButton(text = "처음 화면", onClick = onHome)
        Spacer(Modifier.height(24.dp))
    }
}

// =================================================================================================
// 완료 화면
// =================================================================================================

@Composable
fun DrawerCompleteScreen(
    session: AutomationRuntimeController.AutomationSessionState,
    folderName: String,
    hasAllFilesAccess: Boolean,
    isMoving: Boolean,
    onOpenGooglePhotos: () -> Unit,
    onOpenAllFilesAccess: () -> Unit,
    onMoveNow: () -> Unit,
    onHome: () -> Unit
) {
    ScreenColumn {
        Title("다 끝났어요!", session.drawerStatusText)

        SeniorCard(containerColor = BackupDesign.SuccessContainer, borderColor = BackupDesign.Success) {
            NumberLine("카카오톡 저장 요청", "${session.drawerRequestedCount}개" + (session.drawerTotalCount?.let { " / $it" } ?: ""))
            Spacer(Modifier.height(10.dp))
            NumberLine("'$folderName'로 옮김", "${session.drawerMovedCount}개")
            Spacer(Modifier.height(10.dp))
            NumberLine("옮기지 못함", "${session.drawerMoveFailedCount}개")
            Spacer(Modifier.height(10.dp))
            Text(
                "저장 요청 수는 카카오톡에 저장을 부탁한 개수예요. 동영상이나 만료된 사진은 저장되지 않았을 수 있어요.",
                fontSize = 16.sp, lineHeight = 24.sp, color = BackupDesign.TextSecondary
            )
        }

        if (!hasAllFilesAccess || session.drawerMoveSkippedNoPermission) {
            SeniorCard(containerColor = BackupDesign.WarningContainer, borderColor = BackupDesign.Primary) {
                Text("폴더로 옮기지 못했어요", fontSize = Big, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text("'모든 파일 접근'을 켜고 '지금 옮기기'를 누르면 이번에 저장한 사진만 '$folderName' 폴더로 옮겨요.", fontSize = Body, lineHeight = Line)
                Spacer(Modifier.height(12.dp))
                if (!hasAllFilesAccess) BackupPrimaryButton(text = "파일 접근 켜러 가기", onClick = onOpenAllFilesAccess)
            }
        }
        BackupSecondaryButton(text = if (isMoving) "옮기는 중…" else "지금 옮기기 (늦게 저장된 사진까지)", enabled = !isMoving, onClick = onMoveNow)

        SeniorCard {
            Text("마지막 단계: 구글 포토 백업 켜기", fontSize = Big, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(GOOGLE_PHOTOS_GUIDE.replace("{folder}", folderName), fontSize = Body, lineHeight = Line)
            Spacer(Modifier.height(10.dp))
            Text("한 번만 켜 두면 와이파이에 연결될 때 구글 포토가 알아서 올려요.", fontSize = Body, lineHeight = Line, color = BackupDesign.TextSecondary)
            Spacer(Modifier.height(10.dp))
            Text(GOOGLE_PHOTOS_STORAGE_WARNING, fontSize = Body, lineHeight = Line, color = BackupDesign.Error)
            Spacer(Modifier.height(14.dp))
            BackupPrimaryButton(text = "구글 포토 열기", onClick = onOpenGooglePhotos)
        }

        BackupSecondaryButton(text = "처음 화면", onClick = onHome)
        Spacer(Modifier.height(24.dp))
    }
}
