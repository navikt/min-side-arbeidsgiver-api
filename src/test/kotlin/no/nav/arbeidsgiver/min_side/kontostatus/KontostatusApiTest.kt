package no.nav.arbeidsgiver.min_side.kontostatus

import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.testing.*
import no.nav.arbeidsgiver.min_side.AltinnTilgangerMock
import no.nav.arbeidsgiver.min_side.configureKontonummerRoutes
import no.nav.arbeidsgiver.min_side.infrastruktur.*
import no.nav.arbeidsgiver.min_side.ktorConfig
import no.nav.arbeidsgiver.min_side.mockAltinnTilganger
import no.nav.arbeidsgiver.min_side.services.altinn.AltinnTilganger.AltinnTilgang
import no.nav.arbeidsgiver.min_side.services.altinn.AltinnTilgangerService
import no.nav.arbeidsgiver.min_side.services.altinn.AltinnTilgangerServiceImpl
import no.nav.arbeidsgiver.min_side.services.altinn.RessursMetadataResponse
import no.nav.arbeidsgiver.min_side.services.kontostatus.KontoregisterClient
import no.nav.arbeidsgiver.min_side.services.kontostatus.KontoregisterClientImpl
import no.nav.arbeidsgiver.min_side.services.kontostatus.KontostatusService
import no.nav.arbeidsgiver.min_side.services.kontostatus.kontonummerTilgang
import org.skyscreamer.jsonassert.JSONAssert
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class KontostatusApiTest {

    @Test
    fun `henter kontonummer fra kontoregister`() = runTestApplication(
        externalServicesCfg = {
            mockKontoregister {
                if (call.parameters["orgnummer"] == "42") {
                    call.respondText(
                        //language=JSON
                        """
                        {
                            "mottaker": "42",
                            "kontonr": "12345678901"
                        }
                        """,
                        ContentType.Application.Json
                    )
                } else {
                    call.respond(HttpStatusCode.NotFound)
                }
            }
        },
        dependenciesCfg = {
            provide<TokenXTokenIntrospector> {
                MockTokenIntrospector {
                    if (it == "faketoken") mockIntrospectionResponse.withPid("42") else null
                }
            }
            provide<AzureAdTokenProvider> { successAzureAdTokenProvider }
            provide<KontoregisterClient>(KontoregisterClientImpl::class)
            provide<AltinnTilgangerService> {
                object : AltinnTilgangerService {
                    override suspend fun hentAltinnTilganger(fnr: String, token: String) =
                        TODO("Not yet implemented")

                    override suspend fun harTilgang(orgnr: String, tjeneste: String, fnr: String, token: String) =
                        TODO("Not yet implemented")

                    override suspend fun harOrganisasjon(orgnr: String, fnr: String, token: String) =
                        TODO("Not yet implemented")

                    override suspend fun harRolle(orgnr: String, rolle: String, fnr: String, token: String) =
                        TODO("Not yet implemented")

                    override suspend fun hentRessursMetadata(): RessursMetadataResponse =
                        RessursMetadataResponse(emptyMap())
                }
            }
            provide(KontostatusService::class)
        },
        applicationCfg = {
            ktorConfig()
            configureTokenXAuth()

            configureKontonummerRoutes()
        }
    ) {
        resolve<KontoregisterClient>().hentKontonummer("42").let {
            assertNotNull(it)
            assertEquals("42", it.mottaker)
            assertEquals("12345678901", it.kontonr)
        }

        client.post("ditt-nav-arbeidsgiver-api/api/kontonummerStatus/v1") {
            contentType(ContentType.Application.Json)
            setBody("""{"virksomhetsnummer": "42"}""")
            bearerAuth("faketoken")
        }.let {
            assertEquals(HttpStatusCode.OK, it.status)
            JSONAssert.assertEquals(it.bodyAsText(), """{"status": "OK"}""", true)
        }
    }

    @Test
    fun `finner ikke kontonummer for virksomhet`() = runTestApplication(
        externalServicesCfg = {
            mockKontoregister {
                call.respond(HttpStatusCode.NotFound)
            }
        },
        dependenciesCfg = {
            provide<TokenXTokenIntrospector> {
                MockTokenIntrospector {
                    if (it == "faketoken") mockIntrospectionResponse.withPid("42") else null
                }
            }
            provide<AzureAdTokenProvider> { successAzureAdTokenProvider }
            provide<KontoregisterClient>(KontoregisterClientImpl::class)
            provide<AltinnTilgangerService> {
                object : AltinnTilgangerService {
                    override suspend fun hentAltinnTilganger(fnr: String, token: String) =
                        TODO("Not yet implemented")

                    override suspend fun harTilgang(orgnr: String, tjeneste: String, fnr: String, token: String) =
                        TODO("Not yet implemented")

                    override suspend fun harOrganisasjon(orgnr: String, fnr: String, token: String) =
                        TODO("Not yet implemented")

                    override suspend fun harRolle(orgnr: String, rolle: String, fnr: String, token: String) =
                        TODO("Not yet implemented")

                    override suspend fun hentRessursMetadata(): RessursMetadataResponse =
                        RessursMetadataResponse(emptyMap())
                }
            }
            provide(KontostatusService::class)
        },
        applicationCfg = {
            ktorConfig()
            configureTokenXAuth()

            configureKontonummerRoutes()
        }
    ) {
        assertNull(resolve<KontoregisterClient>().hentKontonummer("123"))

        client.post("ditt-nav-arbeidsgiver-api/api/kontonummerStatus/v1") {
            contentType(ContentType.Application.Json)
            setBody("""{"virksomhetsnummer": "123"}""")
            bearerAuth("faketoken")
        }.let {
            assertEquals(HttpStatusCode.OK, it.status)
            JSONAssert.assertEquals(it.bodyAsText(), """{"status": "MANGLER_KONTONUMMER"}""", true)
        }
    }

    @Test
    fun `henter kontonummer fra kontoregister og returnerer kontonummer og orgnr`() = runTestApplication(
        externalServicesCfg = {
            mockKontoregister {
                if (call.parameters["orgnummer"] == "42") {
                    call.respondText(
                        //language=JSON
                        """
                        {
                            "mottaker": "42",
                            "kontonr": "12345678901"
                        }
                        """,
                        ContentType.Application.Json
                    )
                } else {
                    call.respond(HttpStatusCode.NotFound)
                }
            }
            mockAltinnTilganger(AltinnTilgangerMock.medTilganger(orgnr = "42", tjeneste = kontonummerTilgang))
        },
        dependenciesCfg = {
            provide<TokenXTokenIntrospector> {
                MockTokenIntrospector {
                    if (it == "faketoken") mockIntrospectionResponse.withPid("42") else null
                }
            }
            provide<AzureAdTokenProvider> { successAzureAdTokenProvider }
            provide<TokenXTokenExchanger> { successTokenXTokenExchanger }
            provide<KontoregisterClient>(KontoregisterClientImpl::class)
            provide<AltinnTilgangerService>(AltinnTilgangerServiceImpl::class)
            provide(KontostatusService::class)
        },
        applicationCfg = {
            ktorConfig()
            configureTokenXAuth()

            configureKontonummerRoutes()
        }
    ) {
        resolve<KontoregisterClient>().hentKontonummer("42").let {
            assertEquals("42", it?.mottaker)
            assertEquals("12345678901", it?.kontonr)
        }

        client.post("ditt-nav-arbeidsgiver-api/api/kontonummer/v1")
        {
            setBody(
                """
                {
                    "orgnrForOppslag": "42",
                    "orgnrForTilgangstyring": "42"
                }
                """.trimIndent()
            )
            contentType(ContentType.Application.Json)
            accept(ContentType.Application.Json)
            bearerAuth("faketoken")
        }.let {
            assertEquals(HttpStatusCode.OK, it.status)
            JSONAssert.assertEquals(it.bodyAsText(), """{"status": "OK", "orgnr": "42", "kontonummer": "12345678901"}""", true)
        }
    }

    @Test
    fun `bruker har ikke tilgang til å se kontonummer returnerer 404`() = runTestApplication(
        externalServicesCfg = {
            mockKontoregister {
                if (call.parameters["orgnummer"] == "42") {
                    call.respondText(
                        //language=JSON
                        """
                        {
                            "mottaker": "42",
                            "kontonr": "12345678901"
                        }
                        """,
                        ContentType.Application.Json
                    )
                } else {
                    call.respond(HttpStatusCode.NotFound)
                }
            }
            mockAltinnTilganger(AltinnTilgangerMock.empty)
        },
        dependenciesCfg = {
            provide<TokenXTokenIntrospector> {
                MockTokenIntrospector {
                    if (it == "faketoken") mockIntrospectionResponse.withPid("42") else null
                }
            }
            provide<AzureAdTokenProvider> { successAzureAdTokenProvider }
            provide<TokenXTokenExchanger> { successTokenXTokenExchanger }
            provide<KontoregisterClient>(KontoregisterClientImpl::class)
            provide<AltinnTilgangerService>(AltinnTilgangerServiceImpl::class)
            provide(KontostatusService::class)
        },
        applicationCfg = {
            ktorConfig()
            configureTokenXAuth()

            configureKontonummerRoutes()
        }
    ) {

        resolve<KontoregisterClient>().hentKontonummer("42").let {
            assertEquals("42", it?.mottaker)
            assertEquals("12345678901", it?.kontonr)
        }

        client.post("ditt-nav-arbeidsgiver-api/api/kontonummer/v1")
        {
            setBody(
                """
                {
                    "orgnrForOppslag": "42",
                    "orgnrForTilgangstyring": "42"
                }
                """.trimIndent()
            )
            contentType(ContentType.Application.Json)
            accept(ContentType.Application.Json)
            bearerAuth("faketoken")
        }.let {
            assertEquals(HttpStatusCode.NotFound, it.status)
        }
    }

    @Test
    fun `kontnummer finnes ikke for virksomhet`() = runTestApplication(
        externalServicesCfg = {
            mockKontoregister {
                call.respond(HttpStatusCode.NotFound)
            }
            mockAltinnTilganger(
                AltinnTilgangerMock.medTilganger(orgnr = "42", tjeneste = kontonummerTilgang)
            )
        },
        dependenciesCfg = {
            provide<TokenXTokenIntrospector> {
                MockTokenIntrospector {
                    if (it == "faketoken") mockIntrospectionResponse.withPid("42") else null
                }
            }
            provide<AzureAdTokenProvider> { successAzureAdTokenProvider }
            provide<TokenXTokenExchanger> { successTokenXTokenExchanger }
            provide<KontoregisterClient>(KontoregisterClientImpl::class)
            provide<AltinnTilgangerService>(AltinnTilgangerServiceImpl::class)
            provide(KontostatusService::class)
        },
        applicationCfg = {
            ktorConfig()
            configureTokenXAuth()

            configureKontonummerRoutes()
        }
    ) {

        assertNull(resolve<KontoregisterClient>().hentKontonummer("42"))

        client.post("ditt-nav-arbeidsgiver-api/api/kontonummer/v1")
        {
            setBody(
                """
                {
                    "orgnrForOppslag": "42",
                    "orgnrForTilgangstyring": "42"
                }
                """.trimIndent()
            )
            contentType(ContentType.Application.Json)
            accept(ContentType.Application.Json)
            bearerAuth("faketoken")
        }.let {
            assertEquals(HttpStatusCode.OK, it.status)
            JSONAssert.assertEquals(
                """{"status": "MANGLER_KONTONUMMER", "orgnr":  null, "kontonummer": null}""",
                it.bodyAsText(),
                true
            )
        }
    }

    @Test
    fun `underenhet uten egen tilgang kan slås opp via overordnet enhet`() =
        kontonummerOppslag(orgnrForTilgangstyring = OVERORDNET, orgnrForOppslag = UNDERENHET_UTEN_TILGANG) { status, oppslag ->
            assertEquals(HttpStatusCode.OK, status)
            assertEquals(listOf(UNDERENHET_UTEN_TILGANG), oppslag)
        }

    @Test
    fun `oppslag i annet organisasjonstre gir 404 og kaller ikke kontoregister`() =
        kontonummerOppslag(orgnrForTilgangstyring = OVERORDNET, orgnrForOppslag = ANNET_TRE_UNDERENHET) { status, oppslag ->
            assertEquals(HttpStatusCode.NotFound, status)
            assertEquals(emptyList(), oppslag)
        }

    @Test
    fun `oppslag på overordnet enhet via underenhet gir 404`() =
        kontonummerOppslag(orgnrForTilgangstyring = UNDERENHET_MED_TILGANG, orgnrForOppslag = OVERORDNET) { status, oppslag ->
            assertEquals(HttpStatusCode.NotFound, status)
            assertEquals(emptyList(), oppslag)
        }

    @Test
    fun `oppslag på søsken-underenhet gir 404`() =
        kontonummerOppslag(orgnrForTilgangstyring = UNDERENHET_MED_TILGANG, orgnrForOppslag = UNDERENHET_UTEN_TILGANG) { status, oppslag ->
            assertEquals(HttpStatusCode.NotFound, status)
            assertEquals(emptyList(), oppslag)
        }
}

private const val OVERORDNET = "100000001"
private const val UNDERENHET_UTEN_TILGANG = "100000002"
private const val UNDERENHET_MED_TILGANG = "100000003"
private const val ANNET_TRE_OVERORDNET = "200000001"
private const val ANNET_TRE_UNDERENHET = "200000002"

private fun enhet(
    orgnr: String,
    tilganger: Set<String>,
    underenheter: List<AltinnTilgang> = emptyList(),
) = AltinnTilgang(
    orgnr = orgnr,
    navn = orgnr,
    organisasjonsform = if (underenheter.isEmpty()) "BEDR" else "AS",
    altinn2Tilganger = tilganger,
    altinn3Tilganger = emptySet(),
    underenheter = underenheter,
)

private val toTrær = AltinnTilgangerMock.medTilganger(
    enhet(
        OVERORDNET, setOf(kontonummerTilgang), listOf(
            enhet(UNDERENHET_UTEN_TILGANG, emptySet()),
            enhet(UNDERENHET_MED_TILGANG, setOf(kontonummerTilgang)),
        )
    ),
    enhet(
        ANNET_TRE_OVERORDNET, setOf(kontonummerTilgang), listOf(
            enhet(ANNET_TRE_UNDERENHET, setOf(kontonummerTilgang)),
        )
    ),
)

private fun kontonummerOppslag(
    orgnrForTilgangstyring: String,
    orgnrForOppslag: String,
    assertions: (status: HttpStatusCode, kontoregisterOppslag: List<String>) -> Unit,
) {
    val kontoregisterOppslag = mutableListOf<String>()
    runTestApplication(
        externalServicesCfg = {
            mockKontoregister {
                val orgnummer = call.parameters["orgnummer"]!!
                kontoregisterOppslag.add(orgnummer)
                call.respondText(
                    """{"mottaker": "$orgnummer", "kontonr": "12345678901"}""",
                    ContentType.Application.Json
                )
            }
            mockAltinnTilganger(toTrær)
        },
        dependenciesCfg = {
            provide<TokenXTokenIntrospector> {
                MockTokenIntrospector {
                    if (it == "faketoken") mockIntrospectionResponse.withPid("42") else null
                }
            }
            provide<AzureAdTokenProvider> { successAzureAdTokenProvider }
            provide<TokenXTokenExchanger> { successTokenXTokenExchanger }
            provide<KontoregisterClient>(KontoregisterClientImpl::class)
            provide<AltinnTilgangerService>(AltinnTilgangerServiceImpl::class)
            provide(KontostatusService::class)
        },
        applicationCfg = {
            ktorConfig()
            configureTokenXAuth()
            configureKontonummerRoutes()
        }
    ) {
        val status = client.post("ditt-nav-arbeidsgiver-api/api/kontonummer/v1") {
            setBody("""{"orgnrForOppslag": "$orgnrForOppslag", "orgnrForTilgangstyring": "$orgnrForTilgangstyring"}""")
            contentType(ContentType.Application.Json)
            accept(ContentType.Application.Json)
            bearerAuth("faketoken")
        }.status
        assertions(status, kontoregisterOppslag)
    }
}

private fun ExternalServicesBuilder.mockKontoregister(
    handler: suspend RoutingContext.() -> Unit
) {
    hosts(KontoregisterClient.ingress) {
        install(ContentNegotiation) {
            json()
        }
        routing {
            get(KontoregisterClient.apiPath + "/{orgnummer}") {
                handler()
            }
        }
    }
}