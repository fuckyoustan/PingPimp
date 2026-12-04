package org.pingpimp.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.pingpimp.R

/* ------------------------------------------------------ Support links */

private const val SUPPORT_PAYPAL_URL = "https://paypal.me/bogenk"
private const val SUPPORT_SOCIABUZZ_URL = "https://sociabuzz.com/stan_/tribe"

/**
 * The Support sub-screen, pushed from the Home tab's Support row: the QRIS
 * payment code front and center — every Indonesian e-wallet and mobile
 * banking app can scan it — with the PayPal and Sociabuzz links right below,
 * styled like the About community buttons. The QR itself ships as a vector
 * regenerated from the original poster's payload, so it stays razor sharp at
 * any size and never compresses. It owns the whole window: opaque surface,
 * its own large top bar with the back arrow.
 */
@Composable
fun SupportScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    SubScreenScaffold(
        title = stringResource(R.string.support_title),
        onBack = onBack,
    ) { pad ->
        LazyColumn(contentPadding = contentPadding(pad)) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = ScreenMargin)
                        .clip(RoundedCornerShape(28.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .padding(top = 28.dp, bottom = 24.dp, start = 20.dp, end = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(R.string.support_intro),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(20.dp))
                    Image(
                        painter = painterResource(R.drawable.qris_code),
                        contentDescription = stringResource(R.string.cd_qris),
                        modifier = Modifier
                            .size(220.dp)
                            .clip(RoundedCornerShape(20.dp)),
                    )
                    // The merchant block under the code, like the poster: who is
                    // paid, their NMID, and the national tagline.
                    Text(
                        text = stringResource(R.string.qris_merchant),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                    Text(
                        text = stringResource(R.string.qris_nmid),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    Text(
                        text = stringResource(R.string.qris_tagline),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                    Text(
                        text = stringResource(R.string.support_qris_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    Spacer(Modifier.height(20.dp))
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        FilledTonalButton(
                            onClick = { context.openUri(SUPPORT_PAYPAL_URL) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_heart),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.size(8.dp))
                            Text(stringResource(R.string.support_paypal))
                        }
                        OutlinedButton(
                            onClick = { context.openUri(SUPPORT_SOCIABUZZ_URL) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_star),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.size(8.dp))
                            Text(stringResource(R.string.support_sociabuzz))
                        }
                    }
                }
            }
        }
    }
}

/** Opens [uri], falling back to [fallback] when no handler takes it. */
private fun android.content.Context.openUri(uri: String, fallback: String? = null) {
    val tryOpen: (String) -> Boolean = { target ->
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
            true
        }.getOrDefault(false)
    }
    if (!tryOpen(uri) && fallback != null) tryOpen(fallback)
}
