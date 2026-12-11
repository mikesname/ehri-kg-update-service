package eu.ehri_project.ehri_kg.processors

import eu.ehri_project.ehri_kg.graphql.GraphQLClient
import eu.ehri_project.ehri_kg.helpers.Config
import eu.ehri_project.ehri_kg.helpers.SourceHelper
import eu.ehri_project.ehri_kg.model.EHRIEvent
import eu.ehri_project.ehri_kg.model.EHRIEventTypes
import eu.ehri_project.ehri_kg.model.EHRITypes
import eu.ehri_project.ehri_kg.shexml.ShExMLMappingLauncherProxy
import eu.ehri_project.ehri_kg.sparql.RemoteSparqlStore
import eu.ehri_project.ehri_kg.sparql.SparqlStore
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.runBlocking
import org.apache.jena.query.Dataset
import org.apache.jena.rdf.model.Model
import org.apache.jena.riot.RDFDataMgr
import org.apache.jena.riot.RDFLanguages
import java.io.ByteArrayOutputStream
import kotlin.text.replace

class UpdatesProcessorFactory(val config: Config,
                              val graphQLClient: GraphQLClient,
                              val sparqlStore: SparqlStore = RemoteSparqlStore(
                                  config.get("querySparqlEndpoint"), config.get("updateSparqlEndpoint"))) {

    private val logger = KotlinLogging.logger {}

    fun createUpdateProcessor(type: EHRITypes): UpdatesProcessor {
        logger.info { "Detected entity type $type" }
        return when(type) {
            EHRITypes.COUNTRY ->
                CountriesUpdatesProcessor(
                    config.get("countriesGraphQLQuery"),
                    config.get("countriesShexmlMappingRules"),
                    config.get("countriesDeleteSparqlQuery"),
                    config.get("countriesConstructSparqlQuery"),
                    config,
                    graphQLClient,
                    sparqlStore
                )
            EHRITypes.INSTITUTION ->
                InstitutionsUpdatesProcessor(
                    config.get("institutionsGraphQLQuery"),
                    config.get("institutionsShexmlMappingRules"),
                    config.get("institutionsDeleteSparqlQuery"),
                    config.get("institutionsConstructSparqlQuery"),
                    config,
                    graphQLClient,
                    sparqlStore
                )
            EHRITypes.ARCHIVAL_DESCRIPTION ->
                ArchivalDescriptionsUpdatesProcessor(
                    config.get("archivalDescriptionsGraphQLQuery"),
                    config.get("archivalDescriptionsShexmlMappingRules"),
                    config.get("archivalDescriptionsDeleteSparqlQuery"),
                    config.get("archivalDescriptionsConstructSparqlQuery"),
                    config,
                    graphQLClient,
                    sparqlStore
                )
            EHRITypes.VOCABULARY ->
                VocabulariesUpdatesProcessor(
                    config.get("vocabulariesGraphQLQuery"),
                    config.get("vocabulariesShexmlMappingRules"),
                    config.get("vocabulariesDeleteSparqlQuery"),
                    config.get("vocabulariesConstructSparqlQuery"),
                    config,
                    graphQLClient,
                    sparqlStore
                )
            // The corporate bodies mapping rules map families too
            EHRITypes.CORPORATE_BODY, EHRITypes.FAMILY ->
                HistoricalAgentsUpdatesProcessor(
                    config.get("historicalAgentsGraphQLQuery"),
                    config.get("corporateBodiesShexmlMappingRules"),
                    config.get("historicalAgentsDeleteSparqlQuery"),
                    config.get("historicalAgentsConstructSparqlQuery"),
                    config,
                    graphQLClient,
                    sparqlStore
                )
            EHRITypes.PERSON ->
                HistoricalAgentsUpdatesProcessor(
                    config.get("historicalAgentsGraphQLQuery"),
                    config.get("personsShexmlMappingRules"),
                    config.get("historicalAgentsDeleteSparqlQuery"),
                    config.get("historicalAgentsConstructSparqlQuery"),
                    config,
                    graphQLClient,
                    sparqlStore
                )
            EHRITypes.LINK ->
                LinksUpdatesProcessor(
                    config.get("linksGraphQLQuery"),
                    config.get("linksShexmlMappingRules"),
                    config.get("linksDeleteSparqlQuery"),
                    config.get("linksConstructSparqlQuery"),
                    config,
                    graphQLClient,
                    sparqlStore
                )
        }
    }
}

abstract class UpdatesProcessor(config: Config, private val graphQLClient: GraphQLClient, private val sparqlStore: SparqlStore) {
    abstract val graphQLQuery: String
    abstract val shexmlMappingRules: String
    abstract val deleteSparqlQuery: String
    abstract val constructSparqlQuery: String

    val insertSparqlQuery = config.get("insertSparqlQuery")

    private val logger = KotlinLogging.logger {}

    fun downloadContents(event: EHRIEvent): String {
        val query = SourceHelper.readFile(graphQLQuery)
        val finalQuery = query.replaceFirst("<id>", event.id).replace("\n", "\\n")
        return runBlocking {
            graphQLClient.download(event, finalQuery)
        }
    }

    fun transformToRDF(graphQLResponse: String): Dataset {
        val mappingRules = SourceHelper.readFile(shexmlMappingRules)
        return ShExMLMappingLauncherProxy().convert(mappingRules, graphQLResponse)
    }

    fun create(newContent: Dataset): List<String> {
        logger.info { "Launching INSERT query against the SPARQL endpoint" }
        return execute(insertQuery(newContent))
    }

    fun delete(event: EHRIEvent): List<String> {
        logger.info { "Launching DELETE query against the SPARQL endpoint" }
        return execute(deleteQuery(event))
    }

    fun replace(event: EHRIEvent, newContent: Dataset): List<String> {
        logger.info { "Launching DELETE and INSERT query against the SPARQL endpoint" }
        return execute("${deleteQuery(event)} ;\n${insertQuery(newContent)}")
    }

    fun update(event: EHRIEvent, newContent: Dataset): List<String> {
        return when(event.eventType) {
            EHRIEventTypes.CREATE -> create(newContent)
            EHRIEventTypes.DELETE -> delete(event)
            EHRIEventTypes.UPDATE -> replace(event, newContent)
            else -> error("Event ${event.eventType} not supported")
        }
    }

    fun fetch(event: EHRIEvent): Dataset = transformToRDF(downloadContents(event))

    /** Applies an event to the KG. A deleted entity has nothing to fetch; otherwise the entity is fetched, which fails
     * on a failed request, before anything is deleted */
    fun process(event: EHRIEvent): List<String> = when (event.eventType) {
        EHRIEventTypes.DELETE -> delete(event)
        else -> update(event, fetch(event))
    }

    private fun insertQuery(newContent: Dataset): String {
        val nTriplesNewContent = ByteArrayOutputStream().use {
            RDFDataMgr.write(it, newContent.defaultModel, RDFLanguages.nameToLang("N-Triples"))
            it.toString("UTF-8")
        }
        return SourceHelper.readFile(insertSparqlQuery)
            .replace("<\$ntriplesNewContent>", nTriplesNewContent)
    }

    private fun deleteQuery(event: EHRIEvent): String =
        replaceEntityId(event, SourceHelper.readFile(deleteSparqlQuery))

    private fun execute(query: String): List<String> {
        logger.debug { "Update query: $query" }
        sparqlStore.update(query)
        return listOf(query)
    }

    fun compareGraphs(before: Model, after: Model): List<String> {
        logger.info { "Comparing graphs to generate the report" }
        val beforeList = before.listStatements().toList()
        val afterList = after.listStatements().toList()
        val difference = before.difference(after)
            .union(after.difference(before)).listStatements().toList()
            .map { Pair(it.subject, it.predicate) }.toSet()
        return difference.map { (s, p) ->
            when {
                !before.contains(s, p) && after.contains(s, p) ->
                    "Added: ${afterList.filter { it.subject == s && it.predicate == p }}"
                before.contains(s, p) && !after.contains(s, p) ->
                    "Removed: ${beforeList.filter { it.subject == s && it.predicate == p }}"
                before.contains(s, p) && after.contains(s, p) ->
                    "Modified: ${beforeList.filter { it.subject == s && it.predicate == p }} -> ${afterList.filter { it.subject == s && it.predicate == p }}"
                else -> ""
            }
        }
    }

    fun getDataStatus(event: EHRIEvent): Model {
        val query = replaceEntityId(event, SourceHelper.readFile(constructSparqlQuery))
        return sparqlStore.construct(query)
    }

    open fun replaceEntityId(event: EHRIEvent, fileContent: String): String {
        return fileContent.replace("<\$entityId>", event.id)
    }
}

class InstitutionsUpdatesProcessor(
    override val graphQLQuery: String,
    override val shexmlMappingRules: String,
    override val deleteSparqlQuery: String,
    override val constructSparqlQuery: String,
    config: Config,
    graphQLClient: GraphQLClient,
    sparqlStore: SparqlStore
) : UpdatesProcessor(config, graphQLClient, sparqlStore)

class CountriesUpdatesProcessor(
    override val graphQLQuery: String,
    override val shexmlMappingRules: String,
    override val deleteSparqlQuery: String,
    override val constructSparqlQuery: String,
    config: Config,
    graphQLClient: GraphQLClient,
    sparqlStore: SparqlStore
) : UpdatesProcessor(config, graphQLClient, sparqlStore)

class ArchivalDescriptionsUpdatesProcessor(
    override val graphQLQuery: String,
    override val shexmlMappingRules: String,
    override val deleteSparqlQuery: String,
    override val constructSparqlQuery: String,
    config: Config,
    graphQLClient: GraphQLClient,
    sparqlStore: SparqlStore
) : UpdatesProcessor(config, graphQLClient, sparqlStore)

class LinksUpdatesProcessor(
    override val graphQLQuery: String,
    override val shexmlMappingRules: String,
    override val deleteSparqlQuery: String,
    override val constructSparqlQuery: String,
    config: Config,
    graphQLClient: GraphQLClient,
    sparqlStore: SparqlStore
) : UpdatesProcessor(config, graphQLClient, sparqlStore)

class VocabulariesUpdatesProcessor(
    override val graphQLQuery: String,
    override val shexmlMappingRules: String,
    override val deleteSparqlQuery: String,
    override val constructSparqlQuery: String,
    config: Config,
    graphQLClient: GraphQLClient,
    sparqlStore: SparqlStore
) : UpdatesProcessor(config, graphQLClient, sparqlStore) {
    override fun replaceEntityId(event: EHRIEvent, fileContent: String): String {
        val eventId = event.id
            .replaceFirst("-", "\\/")
            .replaceFirst('_', '-')
        return fileContent.replace("<\$entityId>", eventId)
    }
}

class HistoricalAgentsUpdatesProcessor(
    override val graphQLQuery: String,
    override val shexmlMappingRules: String,
    override val deleteSparqlQuery: String,
    override val constructSparqlQuery: String,
    config: Config,
    graphQLClient: GraphQLClient,
    sparqlStore: SparqlStore
) : UpdatesProcessor(config, graphQLClient, sparqlStore) {
    override fun replaceEntityId(event: EHRIEvent, fileContent: String): String {
        // e.g. ehri_pers-001774 -> ehri-pers/001774, except for families, ehri_fm, which the corporate bodies mapping
        // rules map as ehri-families/<identifier>
        // TODO: rename ehri-families/ to ehri-fm/, after the family's set, here and in the mapping rules' functions
        val eventId = if (event.id.startsWith("ehri_fm-")) event.id.replaceFirst("ehri_fm-", "ehri-families\\/")
            else event.id
                .replaceFirst("-", "\\/")
                .replaceFirst('_', '-')
        return fileContent.replace("<\$entityId>", eventId)
    }
}