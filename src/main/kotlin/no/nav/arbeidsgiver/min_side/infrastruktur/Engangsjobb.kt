package no.nav.arbeidsgiver.min_side.infrastruktur

/**
 * Sikrer at en engangsjobb kun kjøres av én pod, én gang, også på tvers av restart og deploy.
 */
interface EngangsjobbRepository {
    /**
     * Returnerer true dersom kallet reserverte jobben og den skal kjøres,
     * false dersom jobben allerede er reservert (av denne eller en annen pod).
     */
    suspend fun reserver(navn: String): Boolean

    /**
     * Fjerner reservasjonen, slik at jobben kan kjøres på nytt (f.eks. etter at den har feilet).
     */
    suspend fun frigi(navn: String)
}

class EngangsjobbRepositoryImpl(
    private val database: Database,
) : EngangsjobbRepository {
    override suspend fun reserver(navn: String): Boolean =
        database.nonTransactionalExecuteUpdate(
            """
            insert into engangsjobb (navn) values (?)
            on conflict (navn) do nothing
            """
        ) {
            text(navn)
        } == 1

    override suspend fun frigi(navn: String) {
        database.nonTransactionalExecuteUpdate(
            """
            delete from engangsjobb where navn = ?
            """
        ) {
            text(navn)
        }
    }
}
