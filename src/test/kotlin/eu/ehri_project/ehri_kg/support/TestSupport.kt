package eu.ehri_project.ehri_kg.support

import eu.ehri_project.ehri_kg.graphql.GraphQLClient
import eu.ehri_project.ehri_kg.helpers.Config
import eu.ehri_project.ehri_kg.helpers.SourceHelper
import eu.ehri_project.ehri_kg.processors.EHRIUpdatesProcessor
import eu.ehri_project.ehri_kg.sparql.SparqlStore
import java.io.File
import java.util.Properties

/** An events processor writing to [store], with the GraphQL API mocked by [graphQL]. */
fun testProcessor(databaseDir: File, graphQL: GraphQLClient, store: SparqlStore): EHRIUpdatesProcessor =
    EHRIUpdatesProcessor(testConfig(databaseDir), graphQL, store)

/** The service's configuration, with the events history database in [databaseDir]. */
fun testConfig(databaseDir: File): Config {
    val props = Properties()
    SourceHelper.readFileAsInputStream("conf/config.properties").use { props.load(it) }
    props.setProperty("databasePath", File(databaseDir, "eventsHistory.db").path)
    return Config(props)
}
