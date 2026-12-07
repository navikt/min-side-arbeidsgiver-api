package no.nav.arbeidsgiver.min_side.services.altinn

import io.ktor.http.*
import io.ktor.server.request.*
import io.ktor.server.plugins.di.*
import io.ktor.server.response.*
import no.nav.arbeidsgiver.min_side.infrastruktur.TokenResponse
import no.nav.arbeidsgiver.min_side.infrastruktur.TokenXTokenExchanger
import no.nav.arbeidsgiver.min_side.infrastruktur.resolve
import no.nav.arbeidsgiver.min_side.infrastruktur.runTestApplication
import no.nav.arbeidsgiver.min_side.mockAltinnTilganger
import no.nav.arbeidsgiver.min_side.mockAltinnTilgangerMedMetadataHandler
import no.nav.arbeidsgiver.min_side.services.altinn.AltinnTilganger.AltinnTilgang
import no.nav.arbeidsgiver.min_side.services.altinn.LocalizedText
import no.nav.arbeidsgiver.min_side.services.altinn.RessursMetadata
import no.nav.arbeidsgiver.min_side.services.altinn.RessursMetadataResponse
import no.nav.arbeidsgiver.min_side.services.altinn.RessursRegistryRessurs
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue


class AltinnTilgangerServiceTest {

    @Test
    fun `henter organisasjoner fra altinn tilganger proxy`() = runTestApplication(
        externalServicesCfg = {
            mockAltinnTilganger {
                require(call.request.authorization() == "Bearer user-token-x") {
                    // verify token is exchanged and forwarded?
                    "Ugyldig token i kall til altinn tilganger proxy"
                }
                call.respondText(altinnTilgangerResponse, ContentType.Application.Json)
            }
        },
        dependenciesCfg = {
            provide<TokenXTokenExchanger> { object : TokenXTokenExchanger {
                override suspend fun exchange(
                    target: String, userToken: String
                ) = TokenResponse.Success("$userToken-x", 3600)
            } }
            provide<AltinnTilgangerService>(AltinnTilgangerServiceImpl::class)
        }
    ) {
        val altinnService = resolve<AltinnTilgangerService>()
        val tilganger = altinnService.hentAltinnTilganger("42", "user-token")
        assertFalse(tilganger.isError)
        assertEquals(tilganger.hierarki.size, 1)
        assertEquals(
            AltinnTilganger(
                isError = false,
                hierarki = listOf(
                    AltinnTilgang(
                        orgnr = "810825472",
                        navn = "Arbeids- og Velferdsetaten",
                        organisasjonsform = "ORGL",
                        altinn3Tilganger = emptySet(),
                        altinn2Tilganger = emptySet(),
                        roller = emptySet(),
                        underenheter = listOf(
                            AltinnTilgang(
                                orgnr = "910825496",
                                navn = "SLEMMESTAD OG STAVERN REGNSKAP",
                                organisasjonsform = "BEDR",
                                altinn3Tilganger = setOf("test-fager"),
                                altinn2Tilganger = setOf("4936:1"),
                                underenheter = emptyList(),
                                roller = emptySet(),
                            )
                        )
                    )
                ),
                orgNrTilTilganger = mapOf(
                    "910825496" to setOf("test-fager", "4936:1")
                ),
                tilgangTilOrgNr = mapOf(
                    "test-fager" to setOf("910825496"),
                    "4936:1" to setOf("910825496")
                ),
            ),
            tilganger,
        )
        assertTrue(tilganger.tilgangTilOrgNr.containsKey("4936:1"))
    }

    @Test
    fun `harRolle returnerer true når bruker har rollen på orgnr`() = runTestApplication(
        externalServicesCfg = {
            mockAltinnTilganger {
                call.respondText(altinnTilgangerMedRollerResponse, ContentType.Application.Json)
            }
        },
        dependenciesCfg = {
            provide<TokenXTokenExchanger> { object : TokenXTokenExchanger {
                override suspend fun exchange(
                    target: String, userToken: String
                ) = TokenResponse.Success("$userToken-x", 3600)
            } }
            provide<AltinnTilgangerService>(AltinnTilgangerServiceImpl::class)
        }
    ) {
        val altinnService = resolve<AltinnTilgangerService>()
        assertTrue(altinnService.harRolle("910825496", "DAGL", "42", "user-token"))
        assertTrue(altinnService.harRolle("910825496", "HADM", "42", "user-token"))
        assertTrue(altinnService.harRolle("810825472", "BEST", "42", "user-token"))
    }

    @Test
    fun `harRolle returnerer false når bruker ikke har rollen`() = runTestApplication(
        externalServicesCfg = {
            mockAltinnTilganger {
                call.respondText(altinnTilgangerMedRollerResponse, ContentType.Application.Json)
            }
        },
        dependenciesCfg = {
            provide<TokenXTokenExchanger> { object : TokenXTokenExchanger {
                override suspend fun exchange(
                    target: String, userToken: String
                ) = TokenResponse.Success("$userToken-x", 3600)
            } }
            provide<AltinnTilgangerService>(AltinnTilgangerServiceImpl::class)
        }
    ) {
        val altinnService = resolve<AltinnTilgangerService>()
        assertFalse(altinnService.harRolle("910825496", "BEST", "42", "user-token"))
        assertFalse(altinnService.harRolle("810825472", "DAGL", "42", "user-token"))
        assertFalse(altinnService.harRolle("999999999", "DAGL", "42", "user-token"))
    }

    @Test
    fun `harRolle returnerer false når ingen roller finnes`() = runTestApplication(
        externalServicesCfg = {
            mockAltinnTilganger {
                call.respondText(altinnTilgangerResponse, ContentType.Application.Json)
            }
        },
        dependenciesCfg = {
            provide<TokenXTokenExchanger> { object : TokenXTokenExchanger {
                override suspend fun exchange(
                    target: String, userToken: String
                ) = TokenResponse.Success("$userToken-x", 3600)
            } }
            provide<AltinnTilgangerService>(AltinnTilgangerServiceImpl::class)
        }
    ) {
        val altinnService = resolve<AltinnTilgangerService>()
        assertFalse(altinnService.harRolle("910825496", "DAGL", "42", "user-token"))
        assertFalse(altinnService.harRolle("810825472", "DAGL", "42", "user-token"))
    }

    @Test
    fun `hentRessursMetadata henter metadata uten auth-header`() = runTestApplication(
        externalServicesCfg = {
            mockAltinnTilgangerMedMetadataHandler(
                handler = { call.respondText(altinnTilgangerResponse, ContentType.Application.Json) },
                ressursMetadataHandler = {
                    assertNull(call.request.authorization(), "resource-metadata skal ikke ha Authorization-header")
                    call.respond(
                        RessursMetadataResponse(
                            resources = mapOf(
                                "nav_test" to RessursMetadata(
                                    metadata = RessursRegistryRessurs(
                                        identifier = "nav_test",
                                        title = LocalizedText(nb = "Test ressurs"),
                                    ),
                                    grantedByRoles = listOf("dagl"),
                                    grantedByAccessPackages = emptyList(),
                                )
                            )
                        )
                    )
                },
            )
        },
        dependenciesCfg = {
            provide<TokenXTokenExchanger> { object : TokenXTokenExchanger {
                override suspend fun exchange(
                    target: String, userToken: String
                ) = TokenResponse.Success("$userToken-x", 3600)
            } }
            provide<AltinnTilgangerService>(AltinnTilgangerServiceImpl::class)
        }
    ) {
        val altinnService = resolve<AltinnTilgangerService>()
        val metadata = altinnService.hentRessursMetadata()
        assertEquals(1, metadata.resources.size)
        assertEquals("nav_test", metadata.resources["nav_test"]?.metadata?.identifier)
        assertEquals(listOf("dagl"), metadata.resources["nav_test"]?.grantedByRoles)
    }

    @Test
    fun `cacher tilganger per fnr`() {
        val kall = AtomicInteger(0)
        runTestApplication(
            externalServicesCfg = {
                mockAltinnTilganger {
                    kall.incrementAndGet()
                    call.respondText(altinnTilgangerResponse, ContentType.Application.Json)
                }
            },
            dependenciesCfg = { provideTilgangerServiceMedFakeTokenX() }
        ) {
            val altinnService = resolve<AltinnTilgangerService>()
            altinnService.hentAltinnTilganger("11111111111", "token-1")
            altinnService.harOrganisasjon("910825496", "11111111111", "token-2")
            assertEquals(1, kall.get(), "samme fnr skal gi ett oppslag")

            altinnService.hentAltinnTilganger("22222222222", "token-3")
            assertEquals(2, kall.get(), "annet fnr skal gi eget oppslag")
        }
    }

    @Test
    fun `samtidige kall for samme fnr deler ett oppslag`() {
        val kall = AtomicInteger(0)
        runTestApplication(
            externalServicesCfg = {
                mockAltinnTilganger {
                    kall.incrementAndGet()
                    delay(200.milliseconds)
                    call.respondText(altinnTilgangerResponse, ContentType.Application.Json)
                }
            },
            dependenciesCfg = { provideTilgangerServiceMedFakeTokenX() }
        ) {
            val altinnService = resolve<AltinnTilgangerService>()
            coroutineScope {
                List(3) { async { altinnService.hentAltinnTilganger("11111111111", "token") } }.awaitAll()
            }
            assertEquals(1, kall.get())
        }
    }

    @Test
    fun `cacher ikke tilganger med isError`() {
        val kall = AtomicInteger(0)
        runTestApplication(
            externalServicesCfg = {
                mockAltinnTilganger {
                    kall.incrementAndGet()
                    call.respondText(
                        """{"isError": true, "hierarki": [], "orgNrTilTilganger": {}, "tilgangTilOrgNr": {}}""",
                        ContentType.Application.Json
                    )
                }
            },
            dependenciesCfg = { provideTilgangerServiceMedFakeTokenX() }
        ) {
            val altinnService = resolve<AltinnTilgangerService>()
            assertTrue(altinnService.hentAltinnTilganger("11111111111", "token").isError)
            altinnService.hentAltinnTilganger("11111111111", "token")
            assertEquals(2, kall.get())
        }
    }

    @Test
    fun `cachenøkkel inneholder ikke fnr og avhenger av salt`() {
        val fnr = "11111111111"
        val salt = ByteArray(16) { 1 }
        val nøkkel = cacheNøkkel(fnr, salt)

        assertFalse(nøkkel.contains(fnr))
        assertFalse(nøkkel.contains(Base64.getEncoder().encodeToString(fnr.toByteArray())))
        assertEquals(nøkkel, cacheNøkkel(fnr, salt))
        assertNotEquals(nøkkel, cacheNøkkel("22222222222", salt))
        assertNotEquals(nøkkel, cacheNøkkel(fnr, ByteArray(16) { 2 }))
    }

    @Test
    fun `erIOrganisasjonstre godtar kun rot og enheter under rot`() {
        fun enhet(orgnr: String, vararg underenheter: AltinnTilgang) = AltinnTilgang(
            orgnr = orgnr,
            navn = orgnr,
            organisasjonsform = "AS",
            altinn3Tilganger = emptySet(),
            altinn2Tilganger = emptySet(),
            underenheter = underenheter.toList(),
        )
        val tilganger = AltinnTilganger(
            isError = false,
            hierarki = listOf(
                enhet("1", enhet("11", enhet("111")), enhet("12")),
                enhet("2", enhet("21")),
            ),
            orgNrTilTilganger = emptyMap(),
            tilgangTilOrgNr = emptyMap(),
        )

        assertTrue(tilganger.erIOrganisasjonstre(rot = "1", orgnr = "1"))
        assertTrue(tilganger.erIOrganisasjonstre(rot = "1", orgnr = "11"))
        assertTrue(tilganger.erIOrganisasjonstre(rot = "1", orgnr = "111"))
        assertTrue(tilganger.erIOrganisasjonstre(rot = "11", orgnr = "111"))

        assertFalse(tilganger.erIOrganisasjonstre(rot = "11", orgnr = "1"), "overordnet")
        assertFalse(tilganger.erIOrganisasjonstre(rot = "11", orgnr = "12"), "søsken")
        assertFalse(tilganger.erIOrganisasjonstre(rot = "1", orgnr = "21"), "annet tre")
        assertFalse(tilganger.erIOrganisasjonstre(rot = "1", orgnr = "999"), "ukjent orgnr")
        assertFalse(tilganger.erIOrganisasjonstre(rot = "999", orgnr = "999"), "ukjent rot")
    }
}


//language=JSON
private fun DependencyRegistry.provideTilgangerServiceMedFakeTokenX() {
    provide<TokenXTokenExchanger> {
        object : TokenXTokenExchanger {
            override suspend fun exchange(target: String, userToken: String) =
                TokenResponse.Success("$userToken-x", 3600)
        }
    }
    provide<AltinnTilgangerService>(AltinnTilgangerServiceImpl::class)
}

private val altinnTilgangerResponse = """
    {
      "isError": false,
      "hierarki": [
        {
          "orgnr": "810825472",
          "navn": "Arbeids- og Velferdsetaten",
          "organisasjonsform": "ORGL",
          "altinn3Tilganger": [],
          "altinn2Tilganger": [],
          "roller": [],
          "underenheter": [
            {
              "orgnr": "910825496",
              "navn": "SLEMMESTAD OG STAVERN REGNSKAP",
              "organisasjonsform": "BEDR",
              "roller": [],
              "altinn3Tilganger": [
                "test-fager"
              ],
              "altinn2Tilganger": [
                "4936:1"
              ],
              "underenheter": []
            }
          ]
        }
      ],
      "orgNrTilTilganger": {
        "910825496": [
          "test-fager",
          "4936:1"
        ]
      },
      "tilgangTilOrgNr": {
        "test-fager": [
          "910825496"
        ],
        "4936:1": [
          "910825496"
        ]
      }
    }
""".trimIndent()

//language=JSON
private val altinnTilgangerMedRollerResponse = """
    {
      "isError": false,
      "hierarki": [
        {
          "orgnr": "810825472",
          "navn": "Arbeids- og Velferdsetaten",
          "organisasjonsform": "ORGL",
          "altinn3Tilganger": [],
          "altinn2Tilganger": [],
          "roller": ["BEST"],
          "underenheter": [
            {
              "orgnr": "910825496",
              "navn": "SLEMMESTAD OG STAVERN REGNSKAP",
              "organisasjonsform": "BEDR",
              "roller": ["DAGL", "HADM"],
              "altinn3Tilganger": [
                "test-fager"
              ],
              "altinn2Tilganger": [
                "4936:1"
              ],
              "underenheter": []
            }
          ]
        }
      ],
      "orgNrTilTilganger": {
        "910825496": [
          "test-fager",
          "4936:1"
        ]
      },
      "tilgangTilOrgNr": {
        "test-fager": [
          "910825496"
        ],
        "4936:1": [
          "910825496"
        ]
      }
    }
""".trimIndent()
