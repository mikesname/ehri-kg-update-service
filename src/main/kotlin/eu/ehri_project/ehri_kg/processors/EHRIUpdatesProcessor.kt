package eu.ehri_project.ehri_kg.processors

import eu.ehri_project.ehri_kg.database.DatabaseManager
import eu.ehri_project.ehri_kg.graphql.GraphQLClient
import eu.ehri_project.ehri_kg.graphql.GraphQLQueryProcessor
import eu.ehri_project.ehri_kg.helpers.Config
import eu.ehri_project.ehri_kg.helpers.SourceHelper
import eu.ehri_project.ehri_kg.model.EHRIEvent
import eu.ehri_project.ehri_kg.model.EHRITypes
import eu.ehri_project.ehri_kg.model.EHRIUpdateReport
import eu.ehri_project.ehri_kg.model.UnsupportedEntityTypeException
import eu.ehri_project.ehri_kg.sparql.RemoteSparqlStore
import eu.ehri_project.ehri_kg.sparql.SparqlDatasetQueryProcessor
import eu.ehri_project.ehri_kg.sparql.SparqlStore
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.HttpClient
import io.reactivex.rxjava3.core.Flowable
import io.reactivex.rxjava3.core.Single
import org.apache.jena.query.Dataset

class EHRIUpdatesProcessor(val config: Config, graphQLClient: GraphQLClient, sparqlStore: SparqlStore) {

    constructor(config: Config, httpClient: HttpClient) : this(
        config,
        GraphQLQueryProcessor(config.get("graphQLEndpoint"), httpClient),
        RemoteSparqlStore(config.get("querySparqlEndpoint"), config.get("updateSparqlEndpoint"))
    )

    private val updatesProcessorFactory = UpdatesProcessorFactory(config, graphQLClient, sparqlStore)
    val eventDetailsSparqlQuery = config.get("eventDetailsSparqlQuery")
    val emptyEventReport = EHRIUpdateReport(EHRIEvent("", "", "", "", ""), emptyList(), emptyList())
    val database = DatabaseManager(config)
    var previousEventErroredOrNotProcessed = false

    init {
        org.apache.jena.query.ARQ.init()
    }

    private val logger = KotlinLogging.logger {}

    fun process(observable: Single<Flowable<Dataset>>): Single<Flowable<EHRIUpdateReport>> {
        return observable.map {
            it.concatMap {
                Flowable.fromIterable(getEventTypeAndId(it)).map {
                   processEvent(it)
                }.defaultIfEmpty(emptyEventReport)
            }
        }
    }

    fun processEvent(event: EHRIEvent): EHRIUpdateReport {
        try {
            with(updatesProcessorFactory.createUpdateProcessor(selectEntityTypeCase(event.type, event.id))) {
                if(!previousEventErroredOrNotProcessed && database.checkIfSuccessfullyProcessed(event)) {
                    logger.info { "Skipping the event as it was already successfully processed in a previous run: $event" }
                    return emptyEventReport
                } else {
                    previousEventErroredOrNotProcessed = true
                    val dataBefore = getDataStatus(event)
                    val executedQueries = process(event)
                    val dataAfter = getDataStatus(event)
                    val dataDiff = compareGraphs(dataBefore, dataAfter)
                    return EHRIUpdateReport(event, executedQueries, dataDiff)
                }
            }
        } catch (e: UnsupportedEntityTypeException) {
            logger.debug { "Skipping event ${event.eventId}: ${e.message}" }
            return emptyEventReport
        } catch (e: Exception) {
            return EHRIUpdateReport(event, emptyList(), emptyList(), e.stackTraceToString())
        }
    }

    private fun selectEntityTypeCase(type: String, id: String? = "null"): EHRITypes {
        return when(type) {
            "Country" -> EHRITypes.COUNTRY
            "Repository" -> EHRITypes.INSTITUTION
            "DocumentaryUnit" -> EHRITypes.ARCHIVAL_DESCRIPTION
            "CvocConcept" -> EHRITypes.VOCABULARY
            "Link" -> EHRITypes.LINK
            "HistoricalAgent" -> id?.let {
                if(it.startsWith("ehri_cb")) EHRITypes.CORPORATE_BODY
                else if(it.startsWith("ehri_fm")) EHRITypes.FAMILY
                else if(id.startsWith("ehri_pers")) EHRITypes.PERSON
                else null
            } ?: throw UnsupportedEntityTypeException("Unknown or unsupported Historical Agent type for id $id")
            else -> throw UnsupportedEntityTypeException("Unknown or unsupported type $type")
        }
    }

    private fun getEventTypeAndId(dataset: Dataset): List<EHRIEvent> {
        logger.info { "Extracting event information" }
        return extractEvents(dataset, SourceHelper.readFile(eventDetailsSparqlQuery))
            .ifEmpty { emptyList<EHRIEvent>().also { logger.debug { "Empty event received or impossible to extract its information" } } }
    }

    companion object {
        fun extractEvents(dataset: Dataset, eventDetailsSparqlQuery: String): List<EHRIEvent> =
            SparqlDatasetQueryProcessor(dataset).query(eventDetailsSparqlQuery).asSequence().toList().map {
                EHRIEvent(
                    it.getLiteral("eventId").string,
                    it.getLiteral("eventType").string,
                    it.getLiteral("date").string,
                    it.getLiteral("ids").string,
                    it.getLiteral("types").string,
                )
            }
    }
}

