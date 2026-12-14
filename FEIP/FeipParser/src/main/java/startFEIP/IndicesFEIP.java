package startFEIP;

import utils.EsUtils;
import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.Conflicts;
import co.elastic.clients.elasticsearch._types.ElasticsearchException;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.UpdateByQueryResponse;
import co.elastic.clients.json.JsonData;
import constants.IndicesNames;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

public class IndicesFEIP {

	static final Logger log = LoggerFactory.getLogger(IndicesFEIP.class);

	/**
	 * Loads an ES mapping JSON string from a resource file under mappings/.
	 */
	private static String loadMapping(String fileName) {
		try (InputStream is = IndicesFEIP.class.getClassLoader().getResourceAsStream("mappings/" + fileName)) {
			if (is == null) {
				log.error("Mapping resource not found: mappings/{}", fileName);
				return null;
			}
			return new String(is.readAllBytes(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			log.error("Failed to load mapping: mappings/{}", fileName, e);
			return null;
		}
	}

	private static void createIndex(ElasticsearchClient esClient, String indexName, String mappingFile) {
		String mapping = loadMapping(mappingFile);
		if (mapping != null) {
			EsUtils.createIndex(esClient, indexName, mapping);
		}
	}

	/**
	 * Contact, mail and secret ops are rolled back from contact_history, mail_history and
	 * secret_history. Indices built before those existed hold contacts, mails and secrets with no
	 * history, which a rollback would delete and could not rebuild, so they must be rebuilt by a
	 * new parse before parsing resumes.
	 *
	 * @return true, after logging what to do, if any of the three history indices is missing
	 */
	public static boolean lacksPersonalHistory(ElasticsearchClient esClient) {
		boolean lacks = false;
		for (String index : new String[]{IndicesNames.CONTACT_HISTORY, IndicesNames.MAIL_HISTORY, IndicesNames.SECRET_HISTORY}) {
			if (EsUtils.noSuchIndex(esClient, index)) {
				log.error("Index {} does not exist.", index);
				lacks = true;
			}
		}
		if (lacks) {
			log.error("These FEIP indices were built before contact, mail and secret kept histories. "
					+ "Run 'Start New Parse from file' to rebuild them; resuming would leave those three "
					+ "protocols unable to roll back.");
		}
		return lacks;
	}

	/**
	 * Map the fields added to existing indices since they were created. Third-party Nobody
	 * announcements store the announced FID as freer_history.fid, which rollbacks look up with a
	 * terms query; left to dynamic mapping it would become analyzed text and the lookup would
	 * miss. Must run before parsing writes the first such history.
	 */
	public static void addNewMappings(ElasticsearchClient esClient) {
		putKeyword(esClient, IndicesNames.FREER_HISTORY, "fid");
		putKeyword(esClient, IndicesNames.NOBODY, "announcer");
		rebuildStatementIfPublisherIsText(esClient);
	}

	private static final String STATEMENT_REBUILD = IndicesNames.STATEMENT + "_rebuild";

	/**
	 * The statement mapping once declared owner, active and lastHeight, none of which the parser
	 * writes, and not publisher, which it does. Indices built from it got publisher through
	 * dynamic mapping as analysed text, so an exact terms query on a mixed-case FID matched
	 * nothing: clients had to query publisher.keyword as well. statement.json maps publisher as
	 * wildcard now, like the other five Publish indices, but ES cannot change a field's type in
	 * place, so an index built before that is rebuilt here: copied aside, recreated from the
	 * current mapping, and copied back. Statements are never updated, so the copy is the whole
	 * index. A run interrupted between the delete and the copy back finds the aside copy on the
	 * next start and finishes from it.
	 */
	static void rebuildStatementIfPublisherIsText(ElasticsearchClient esClient) {
		String index = IndicesNames.STATEMENT;
		try {
			boolean haveIndex = !EsUtils.noSuchIndex(esClient, index);
			boolean haveAside = !EsUtils.noSuchIndex(esClient, STATEMENT_REBUILD);
			if (haveIndex && publisherIsWildcard(esClient, index)) {
				if (haveAside) EsUtils.deleteIndex(esClient, STATEMENT_REBUILD);
				return;
			}
			if (!haveIndex && !haveAside) return;
			String mapping = loadMapping("statement.json");
			if (mapping == null) return;

			if (haveIndex) {
				// A stale aside copy from a run that failed before the delete is not trusted:
				// the live index is the authority until it is gone.
				if (haveAside) EsUtils.deleteIndex(esClient, STATEMENT_REBUILD);
				log.info("Rebuilding {}: its publisher field is analysed text, not wildcard.", index);
				if (!created(esClient, STATEMENT_REBUILD, mapping)) return;
				long copied = copy(esClient, index, STATEMENT_REBUILD);
				long had = count(esClient, index);
				if (copied != had) {
					log.error("Rebuilding {} stopped: copied {} of {} documents. {} is untouched.",
							index, copied, had, index);
					return;
				}
				EsUtils.deleteIndex(esClient, index);
			}
			if (!created(esClient, index, mapping)) return;
			long restored = copy(esClient, STATEMENT_REBUILD, index);
			long aside = count(esClient, STATEMENT_REBUILD);
			if (restored != aside) {
				log.error("Rebuilding {}: restored {} of {} documents. {} is kept; restart to retry.",
						index, restored, aside, STATEMENT_REBUILD);
				return;
			}
			EsUtils.deleteIndex(esClient, STATEMENT_REBUILD);
			log.info("Rebuilt {} with publisher as wildcard: {} statements.", index, restored);
		} catch (Exception e) {
			log.error("Rebuilding {} failed. Queries on publisher keep needing publisher.keyword.", index, e);
		}
	}

	private static boolean publisherIsWildcard(ElasticsearchClient esClient, String index) throws IOException {
		var mappings = esClient.indices().getMapping(g -> g.index(index)).result().get(index);
		if (mappings == null || mappings.mappings() == null) return false;
		var publisher = mappings.mappings().properties().get("publisher");
		// No publisher at all means no statement was ever written; recreating is harmless then,
		// and it lands the right mapping before the first one is.
		return publisher != null && publisher.isWildcard();
	}

	/**
	 * Create from the mapping and check it took: EsUtils.createIndex logs and swallows a failure,
	 * and a reindex into a missing index would create it with the dynamic mapping being escaped.
	 */
	private static boolean created(ElasticsearchClient esClient, String index, String mapping) throws IOException {
		EsUtils.createIndex(esClient, index, mapping);
		if (!EsUtils.noSuchIndex(esClient, index) && publisherIsWildcard(esClient, index)) return true;
		log.error("Rebuilding {} stopped: {} could not be created with publisher as wildcard.",
				IndicesNames.STATEMENT, index);
		return false;
	}

	private static long copy(ElasticsearchClient esClient, String from, String to) throws IOException {
		esClient.reindex(r -> r.source(s -> s.index(from)).dest(d -> d.index(to))
				.refresh(true).waitForCompletion(true));
		return count(esClient, to);
	}

	private static long count(ElasticsearchClient esClient, String index) throws IOException {
		esClient.indices().refresh(r -> r.index(index));
		return esClient.count(c -> c.index(index)).count();
	}

	private static void putKeyword(ElasticsearchClient esClient, String index, String field) {
		try {
			if (EsUtils.noSuchIndex(esClient, index)) return;
			esClient.indices().putMapping(p -> p.index(index).properties(field, pr -> pr.keyword(k -> k)));
		} catch (Exception e) {
			log.error("Failed to map {}.{} as keyword. If it was already mapped as text, rebuild {} with a new parse.",
					index, field, index, e);
		}
	}

	public static void createAllIndices(ElasticsearchClient esClient) throws ElasticsearchException {

		if (esClient == null) {
			log.info("Create a Java client for ES first.");
			return;
		}

		// Identity
		createIndex(esClient, IndicesNames.NID, "nid.json");
		createIndex(esClient, IndicesNames.FREER_HISTORY, "freer_history.json");
		createIndex(esClient, IndicesNames.REPUTATION_HISTORY, "reputation_history.json");
		createIndex(esClient, IndicesNames.FEIP_MARK, "feip_mark.json");

		// Construct
		createIndex(esClient, IndicesNames.PROTOCOL, "protocol.json");
		createIndex(esClient, IndicesNames.PROTOCOL_HISTORY, "protocol_history.json");
		createIndex(esClient, IndicesNames.CODE, "code.json");
		createIndex(esClient, IndicesNames.CODE_HISTORY, "code_history.json");
		createIndex(esClient, IndicesNames.SERVICE, "service.json");
		createIndex(esClient, IndicesNames.SERVICE_HISTORY, "service_history.json");
		createIndex(esClient, IndicesNames.APP, "app.json");
		createIndex(esClient, IndicesNames.APP_HISTORY, "app_history.json");

		// Organize
		createIndex(esClient, IndicesNames.SQUARE, "square.json");
		createIndex(esClient, IndicesNames.SQUARE_HISTORY, "square_history.json");
		createIndex(esClient, IndicesNames.TEAM, "team.json");
		createIndex(esClient, IndicesNames.TEAM_HISTORY, "team_history.json");

		// Personal
		createIndex(esClient, IndicesNames.CONTACT, "contact.json");
		createIndex(esClient, IndicesNames.MAIL, "mail.json");
		createIndex(esClient, IndicesNames.SECRET, "secret.json");
		createIndex(esClient, IndicesNames.CONTACT_HISTORY, "contact_history.json");
		createIndex(esClient, IndicesNames.MAIL_HISTORY, "mail_history.json");
		createIndex(esClient, IndicesNames.SECRET_HISTORY, "secret_history.json");
		createIndex(esClient, IndicesNames.BOX, "box.json");
		createIndex(esClient, IndicesNames.BOX_HISTORY, "box_history.json");

		// Publish
		createIndex(esClient, IndicesNames.STATEMENT, "statement.json");
		createIndex(esClient, IndicesNames.TEXT, "text.json");
		createIndex(esClient, IndicesNames.TEXT_HISTORY, "text_history.json");
		createIndex(esClient, IndicesNames.REMARK, "remark.json");
		createIndex(esClient, IndicesNames.REMARK_HISTORY, "remark_history.json");
		createIndex(esClient, IndicesNames.SOUND, "sound.json");
		createIndex(esClient, IndicesNames.SOUND_HISTORY, "sound_history.json");
		createIndex(esClient, IndicesNames.IMAGE, "image.json");
		createIndex(esClient, IndicesNames.IMAGE_HISTORY, "image_history.json");
		createIndex(esClient, IndicesNames.VIDEO, "video.json");
		createIndex(esClient, IndicesNames.VIDEO_HISTORY, "video_history.json");

		// Finance
		createIndex(esClient, IndicesNames.PROOF, "proof.json");
		createIndex(esClient, IndicesNames.PROOF_HISTORY, "proof_history.json");
		createIndex(esClient, IndicesNames.TOKEN, "token.json");
		createIndex(esClient, IndicesNames.TOKEN_HOLDER, "token_holder.json");
		createIndex(esClient, IndicesNames.TOKEN_HISTORY, "token_history.json");

		// Other
		createIndex(esClient, IndicesNames.NOBODY, "nobody.json");
		createIndex(esClient, IndicesNames.NEWS, "news.json");
	}

	private static final int CLEAR_FREER_ATTEMPTS = 10;

	/**
	 * Removes the FEIP-managed fields ({@link FeipConstants#FREER_FEIP_FIELDS}) from every freer
	 * document, keeping the chain fields FchParser writes. A parse from 0 rebuilds them; left in
	 * place, the replay meets its own earlier results (a master "already set", CIDs already used)
	 * and refuses ops the chain accepted. FchParser may update a freer meanwhile, so conflicting
	 * documents are retried until none still holds a FEIP field.
	 *
	 * @return true if every freer document is clear
	 */
	public static boolean clearFreerFeipFields(ElasticsearchClient esClient) throws IOException {
		List<Query> holders = FeipConstants.FREER_FEIP_FIELDS.stream()
				.map(f -> Query.of(q -> q.exists(e -> e.field(f))))
				.toList();
		Map<String, JsonData> params = Map.of("fields", JsonData.of(FeipConstants.FREER_FEIP_FIELDS));

		for (int attempt = 1; attempt <= CLEAR_FREER_ATTEMPTS; attempt++) {
			UpdateByQueryResponse response = esClient.updateByQuery(u -> u
					.index(IndicesNames.FREER)
					.conflicts(Conflicts.Proceed)
					.refresh(true)
					.query(q -> q.bool(b -> b.should(holders).minimumShouldMatch("1")))
					.script(sc -> sc.inline(in -> in
							.lang("painless")
							.source("for (f in params.fields) { ctx._source.remove(f); }")
							.params(params))));
			long updated = response.updated() == null ? 0 : response.updated();
			long conflicts = response.versionConflicts() == null ? 0 : response.versionConflicts();
			boolean failed = response.failures() != null && !response.failures().isEmpty();
			log.info("Clearing FEIP fields on freer, attempt {}: {} cleared, {} conflicts{}.",
					attempt, updated, conflicts, failed ? ", failures " + response.failures() : "");
			if (!failed && conflicts == 0) return true;
		}
		log.error("Freer documents still hold FEIP fields after {} attempts.", CLEAR_FREER_ATTEMPTS);
		return false;
	}

	public static void deleteAllIndices(ElasticsearchClient esClient) throws IOException {

		if (esClient == null) {
			log.info("Create a Java client for ES first.");
			return;
		}

		EsUtils.deleteIndex(esClient, IndicesNames.FREER_HISTORY);
		EsUtils.deleteIndex(esClient, IndicesNames.REPUTATION_HISTORY);
		EsUtils.deleteIndex(esClient, IndicesNames.FEIP_MARK);

		EsUtils.deleteIndex(esClient, IndicesNames.PROTOCOL);
		EsUtils.deleteIndex(esClient, IndicesNames.PROTOCOL_HISTORY);
		EsUtils.deleteIndex(esClient, IndicesNames.CODE);
		EsUtils.deleteIndex(esClient, IndicesNames.CODE_HISTORY);
		EsUtils.deleteIndex(esClient, IndicesNames.SERVICE);
		EsUtils.deleteIndex(esClient, IndicesNames.SERVICE_HISTORY);
		EsUtils.deleteIndex(esClient, IndicesNames.APP);
		EsUtils.deleteIndex(esClient, IndicesNames.APP_HISTORY);

		EsUtils.deleteIndex(esClient, IndicesNames.SQUARE);
		EsUtils.deleteIndex(esClient, IndicesNames.SQUARE_HISTORY);
		EsUtils.deleteIndex(esClient, IndicesNames.TEAM);
		EsUtils.deleteIndex(esClient, IndicesNames.TEAM_HISTORY);

		EsUtils.deleteIndex(esClient, IndicesNames.CONTACT);
		EsUtils.deleteIndex(esClient, IndicesNames.MAIL);
		EsUtils.deleteIndex(esClient, IndicesNames.SECRET);
		EsUtils.deleteIndex(esClient, IndicesNames.CONTACT_HISTORY);
		EsUtils.deleteIndex(esClient, IndicesNames.MAIL_HISTORY);
		EsUtils.deleteIndex(esClient, IndicesNames.SECRET_HISTORY);
		EsUtils.deleteIndex(esClient, IndicesNames.BOX);
		EsUtils.deleteIndex(esClient, IndicesNames.BOX_HISTORY);

		EsUtils.deleteIndex(esClient, IndicesNames.STATEMENT);
		EsUtils.deleteIndex(esClient, IndicesNames.TEXT);
		EsUtils.deleteIndex(esClient, IndicesNames.REMARK);
		EsUtils.deleteIndex(esClient, IndicesNames.TEXT_HISTORY);
		EsUtils.deleteIndex(esClient, IndicesNames.REMARK_HISTORY);
		EsUtils.deleteIndex(esClient, IndicesNames.SOUND);
		EsUtils.deleteIndex(esClient, IndicesNames.SOUND_HISTORY);
		EsUtils.deleteIndex(esClient, IndicesNames.IMAGE);
		EsUtils.deleteIndex(esClient, IndicesNames.IMAGE_HISTORY);
		EsUtils.deleteIndex(esClient, IndicesNames.VIDEO);
		EsUtils.deleteIndex(esClient, IndicesNames.VIDEO_HISTORY);
		EsUtils.deleteIndex(esClient, IndicesNames.PROOF);
		EsUtils.deleteIndex(esClient, IndicesNames.PROOF_HISTORY);
		EsUtils.deleteIndex(esClient, IndicesNames.NID);
		EsUtils.deleteIndex(esClient, IndicesNames.TOKEN);
		EsUtils.deleteIndex(esClient, IndicesNames.TOKEN_HOLDER);
		EsUtils.deleteIndex(esClient, IndicesNames.TOKEN_HISTORY);
		EsUtils.deleteIndex(esClient, IndicesNames.NOBODY);
		EsUtils.deleteIndex(esClient, IndicesNames.NEWS);
	}
}
