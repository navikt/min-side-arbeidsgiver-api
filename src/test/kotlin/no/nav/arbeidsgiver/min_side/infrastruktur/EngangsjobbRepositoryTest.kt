package no.nav.arbeidsgiver.min_side.infrastruktur

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EngangsjobbRepositoryTest {

    @Test
    fun `kun første reservasjon av en jobb lykkes`() = testApplicationWithDatabase { db ->
        val repository = EngangsjobbRepositoryImpl(db)

        assertTrue(repository.reserver("jobb-a"))
        assertFalse(repository.reserver("jobb-a"))
        assertTrue(repository.reserver("jobb-b"))
    }

    @Test
    fun `frigitt jobb kan reserveres på nytt`() = testApplicationWithDatabase { db ->
        val repository = EngangsjobbRepositoryImpl(db)

        assertTrue(repository.reserver("jobb-a"))
        repository.frigi("jobb-a")
        assertTrue(repository.reserver("jobb-a"))
    }
}
