package no.nav.arbeidsgiver.min_side.services.altinn

import com.github.benmanes.caffeine.cache.AsyncCache
import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.plugins.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.request.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.micrometer.core.instrument.binder.cache.CaffeineCacheMetrics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.future.await
import kotlinx.coroutines.future.future
import kotlinx.serialization.Serializable
import no.nav.arbeidsgiver.min_side.infrastruktur.Metrics
import no.nav.arbeidsgiver.min_side.infrastruktur.Miljø.Companion.clusterName
import no.nav.arbeidsgiver.min_side.infrastruktur.TokenXTokenExchanger
import no.nav.arbeidsgiver.min_side.infrastruktur.defaultJson
import no.nav.arbeidsgiver.min_side.infrastruktur.getOrCompute
import no.nav.arbeidsgiver.min_side.services.altinn.AltinnTilganger.AltinnTilgang
import no.nav.arbeidsgiver.min_side.services.altinn.AltinnTilgangerService.Companion.audience
import no.nav.arbeidsgiver.min_side.services.altinn.AltinnTilgangerService.Companion.ingress
import java.util.concurrent.TimeUnit

interface AltinnTilgangerService {
    companion object {
        val audience = "$clusterName:fager:arbeidsgiver-altinn-tilganger"
        val ingress = "http://arbeidsgiver-altinn-tilganger.fager"
    }

    /**
     * [fnr] er cachenøkkel og må være den innloggede brukeren som eier [token].
     */
    suspend fun hentAltinnTilganger(fnr: String, token: String): AltinnTilganger
    suspend fun hentRessursMetadata(): RessursMetadataResponse
    suspend fun harTilgang(orgnr: String, tjeneste: String, fnr: String, token: String): Boolean
    suspend fun harOrganisasjon(orgnr: String, fnr: String, token: String): Boolean
    suspend fun harRolle(orgnr: String, rolle: String, fnr: String, token: String): Boolean
}

class AltinnTilgangerServiceImpl(
    defaultHttpClient : HttpClient,
    private val tokenExchanger: TokenXTokenExchanger,
) : AltinnTilgangerService {

    private val httpClient = defaultHttpClient.config {
        install(ContentNegotiation) {
            json(defaultJson)
        }

        install(HttpTimeout) {
            this.requestTimeoutMillis = 120_000
        }
    }

    /**
     * Nøkkelen er fnr, ikke token. Frontend cacher TokenX-tokenet per pod, så samme bruker
     * kommer med ett token per frontend-pod, og med token som nøkkel ville samme svar ligget
     * i flere kopier.
     * Asynkron cache gjør at samtidige kall for samme fnr venter på ett felles oppslag.
     */
    private val tilgangerCache: AsyncCache<String, AltinnTilganger> =
        Caffeine.newBuilder()
            .maximumWeight(TILGANGER_CACHE_MAKS_BYTES)
            .weigher { _: String, tilganger: AltinnTilganger -> tilganger.beregnetHeapBytes() }
            .expireAfterWrite(10, TimeUnit.MINUTES)
            .recordStats()
            .buildAsync<String, AltinnTilganger>()
            .also { CaffeineCacheMetrics.monitor(Metrics.meterRegistry, it, "altinn_tilganger") }

    private val metadataCache: Cache<String, RessursMetadataResponse> =
        Caffeine.newBuilder()
            .maximumSize(1)
            .expireAfterWrite(5, TimeUnit.MINUTES)
            .recordStats()
            .build()

    override suspend fun hentAltinnTilganger(fnr: String, token: String): AltinnTilganger {
        // Uten Job: oppslaget skal ikke avbrytes om kallet som startet det avbrytes, andre kan vente på det.
        val kontekst = currentCoroutineContext().minusKey(Job)
        val oppslag = tilgangerCache.get(fnr) { _, _ ->
            CoroutineScope(kontekst).future { hentAltinnTilgangerFraProxy(token) }
        }
        return oppslag.await().also {
            if (it.isError) {
                tilgangerCache.asMap().remove(fnr, oppslag)
            }
        }
    }

    override suspend fun hentRessursMetadata(): RessursMetadataResponse =
        metadataCache.getOrCompute("all") {
            hentRessursMetadataFraProxy()
        }

    override suspend fun harTilgang(orgnr: String, tjeneste: String, fnr: String, token: String) =
        hentAltinnTilganger(fnr, token).harTilgang(orgnr, tjeneste)

    override suspend fun harOrganisasjon(orgnr: String, fnr: String, token: String) =
        hentAltinnTilganger(fnr, token).harOrganisasjon(orgnr)

    override suspend fun harRolle(orgnr: String, rolle: String, fnr: String, token: String) =
        hentAltinnTilganger(fnr, token).harRolle(orgnr, rolle)

    private suspend fun hentAltinnTilgangerFraProxy(token: String): AltinnTilganger {
        val token = tokenExchanger.exchange(
            target = audience,
            userToken = token,
        ).fold(
            onSuccess = { it.accessToken },
            onError = { throw Exception("Failed to exchange token: ${it.error}") }
        )

        return httpClient.post {
            url {
                takeFrom(ingress)
                path("/altinn-tilganger")
            }
            contentType(ContentType.Application.Json)
            accept(ContentType.Application.Json)
            bearerAuth(token)
        }.body()
    }

    private suspend fun hentRessursMetadataFraProxy(): RessursMetadataResponse =
        httpClient.get {
            url {
                takeFrom(ingress)
                path("/resource-metadata")
            }
            accept(ContentType.Application.Json)
        }.body()
}


internal const val TILGANGER_CACHE_MAKS_BYTES = 200L * 1024 * 1024

/**
 * Beregner heap-bruken til svaret ved å telle strengene med faktisk lengde, oppføringene i
 * samlingene og selve objektene. Kostnaden per objekt følger HotSpot på 64-bit med compressed
 * oops og compact strings. Målt mot JOL på ulike brukerprofiler ligger beregningen 8–15 % over
 * faktisk størrelse.
 */
internal fun AltinnTilganger.beregnetHeapBytes(): Int {
    val total = OBJEKT_BYTES + liste(hierarki.size) + hierarki.sumOf { it.heapBytes() } +
        orgNrTilTilganger.heapBytes() + tilgangTilOrgNr.heapBytes() + liste(orgnrFlattened.size)
    return total.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
}

// String 24 + byte[]-header 16, LinkedHashMap.Entry 40, LinkedHashSet 16 + LinkedHashMap 56 + tabellheader 16,
// ArrayList 24 + arrayheader 16. OBJEKT_BYTES dekker AltinnTilgang (44) rundet opp til 8.
private const val OBJEKT_BYTES = 48L
private const val STRENG_BYTES = 24L + 16L
private const val HASH_OPPFØRING_BYTES = 40L
private const val HASH_SAMLING_BYTES = 72L + 16L
private const val LISTE_BYTES = 24L + 16L
private const val REFERANSE_BYTES = 4L

private fun AltinnTilganger.AltinnTilgang.heapBytes(): Long =
    OBJEKT_BYTES + streng(orgnr) + streng(navn) + streng(organisasjonsform) +
        sett(altinn3Tilganger) + sett(altinn2Tilganger) + sett(roller) + sett(tilgangspakker) +
        liste(underenheter.size) + underenheter.sumOf { it.heapBytes() }

private fun Map<String, Set<String>>.heapBytes(): Long =
    hashSamling(size) + entries.sumOf { (nøkkel, verdier) -> streng(nøkkel) + sett(verdier) }

private fun streng(s: String) = STRENG_BYTES + (s.length + 7L) / 8 * 8

private fun sett(verdier: Set<String>) = hashSamling(verdier.size) + verdier.sumOf { streng(it) }

private fun hashSamling(antall: Int): Long {
    val tabell = maxOf(16, Integer.highestOneBit(maxOf(1, antall * 4 / 3)) * 2)
    return HASH_SAMLING_BYTES + REFERANSE_BYTES * tabell + HASH_OPPFØRING_BYTES * antall
}

private fun liste(antall: Int) = LISTE_BYTES + REFERANSE_BYTES * antall

@Serializable
data class AltinnTilganger(
    val isError: Boolean,
    val hierarki: List<AltinnTilgang>,
    val orgNrTilTilganger: Map<String, Set<String>>,
    val tilgangTilOrgNr: Map<String, Set<String>>,
) {
    @Serializable
    data class AltinnTilgang(
        val orgnr: String,
        val navn: String,
        val organisasjonsform: String,
        val altinn3Tilganger: Set<String>,
        val altinn2Tilganger: Set<String>,
        val roller: Set<String> = emptySet(),
        val tilgangspakker: Set<String> = emptySet(),
        val underenheter: List<AltinnTilgang>,
    )

    val orgnrFlattened = hierarki.flatMap { flatten(it) { e -> e.orgnr } }

    fun harOrganisasjon(orgnr: String) = orgnrFlattened.any { it == orgnr }

    fun harTilgang(orgnr: String, tjeneste: String) = orgNrTilTilganger[orgnr]?.contains(tjeneste) ?: false

    fun harRolle(orgnr: String, rolle: String) =
        hierarki.flatMap { flatten(it) { e -> e.takeIf { it.orgnr == orgnr } } }
            .any { rolle in it.roller }

    /**
     * Sann dersom [orgnr] er [rot] selv eller ligger under [rot] i brukerens hierarki.
     * Går kun nedover fra [rot]: overordnet enhet, søsken eller et annet tre gir false.
     */
    fun erIOrganisasjonstre(rot: String, orgnr: String) =
        hierarki.flatMap { flatten(it) { e -> e.takeIf { it.orgnr == rot } } }
            .any { node -> flatten(node) { e -> e.orgnr }.contains(orgnr) }
}

fun <T> flatten(
    e: AltinnTilgang,
    mapFn: (AltinnTilgang) -> T?
): List<T> = listOfNotNull(
    mapFn(e)
) + e.underenheter.flatMap { flatten(it, mapFn) }

@Serializable
data class LocalizedText(
    val nb: String? = null,
    val nn: String? = null,
    val en: String? = null,
)

@Serializable
data class RessursRegistryRessurs(
    val identifier: String,
    val title: LocalizedText = LocalizedText(),
    val rightDescription: LocalizedText = LocalizedText(),
    val resourceType: String? = null,
    val status: String? = null,
    val delegable: Boolean? = null,
)

@Serializable
data class RessursMetadata(
    val metadata: RessursRegistryRessurs,
    val grantedByRoles: List<String>,
    val grantedByAccessPackages: List<String>,
)

@Serializable
data class RessursMetadataResponse(
    val resources: Map<String, RessursMetadata>,
    val accessPackages: Map<String, AccessPackageMetadata> = emptyMap(),
    val roles: Map<String, RolleMetadata> = emptyMap(),
)

@Serializable
data class RolleMetadata(
    val name: String? = null,
    val description: String? = null,
)

@Serializable
data class AccessPackageMetadata(
    val name: String? = null,
    val description: String? = null,
    val area: AccessPackageArea? = null,
)

@Serializable
data class AccessPackageArea(
    val urn: String? = null,
    val name: String? = null,
    val description: String? = null,
)
