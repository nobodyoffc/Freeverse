package startFEIP;

import data.fcData.Module;
import data.feipData.ServiceType;
import ui.Menu;
import config.Settings;
import config.Starter;
import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.SortOrder;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.json.JsonData;

import constants.IndicesNames;
import data.feipData.Service;
import utils.FileUtils;
import utils.JsonUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static constants.FieldNames.LAST_HEIGHT;
import static constants.FieldNames.LAST_INDEX;
import static startFEIP.IndicesFEIP.createAllIndices;
import static startFEIP.IndicesFEIP.deleteAllIndices;

public class StartFEIP {
	public static long CddCheckHeight=4000000;
	public static long CddRequired=1;

	private static final Logger log = LoggerFactory.getLogger(StartFEIP.class);

	// Active parser reference for graceful shutdown
	private static volatile FileParser activeParser;

	private final static String APP_NAME = "FEIP Parser";
	// Names config/FEIP_settings.json.
	private final static String SETTINGS_NAME = "FEIP";


	public static void main(String[] args) {
		Menu.welcome(APP_NAME);
		BufferedReader br = new BufferedReader(new InputStreamReader(System.in));

		Map<String,Object>  settingMap = new HashMap<> ();
		settingMap.put(Settings.OP_RETURN_PATH, FileUtils.getUserDir()+"/opreturn");
		settingMap.put(Settings.LISTEN_PATH,settingMap.get(Settings.OP_RETURN_PATH));

		List<Module> modules = new ArrayList<>();
		modules.add(new Module(Service.class.getSimpleName(), ServiceType.ES.name()));

		Settings settings = Starter.startMuteServer(SETTINGS_NAME, settingMap, br, modules,null);
		if(settings ==null)return;
		String opReturnJsonPath = (String) settings.getSettingMap().get(Settings.OP_RETURN_PATH);

		//Prepare API clients
		ElasticsearchClient esClient = (ElasticsearchClient) settings.getClient(ServiceType.ES);

		// Register shutdown hook for graceful termination
		Runtime.getRuntime().addShutdownHook(new Thread(() -> {
			log.info("Shutdown signal received.");
			FileParser parser = activeParser;
			if (parser != null) {
				parser.requestStop();
			}
			log.info("FEIP Parser shutdown complete.");
		}, "feip-shutdown-hook"));

		Menu menu = new Menu(APP_NAME);
		menu.add("Start New Parse from file", () -> startNewParse(opReturnJsonPath, br, esClient));
		menu.add("Restart from interruption", () -> restartFromFile(esClient, opReturnJsonPath));
		menu.add("Manual start from a height", () -> restartSinceHeight(opReturnJsonPath, br, esClient));
		menu.add("Reparse ID list", () -> reparseIdList(br, esClient));
		menu.add("Config", () -> settings.setting(br, null));

		menu.showAndSelect(br);
	}

	private static void reparseIdList(BufferedReader br, ElasticsearchClient esClient)  {
		log.info("Input the name of ES index:");
		try{
			String index = br.readLine();
			log.info("Input the ID list in compressed Json string:");
			String idListJsonStr = br.readLine();
			List<String> idList = JsonUtils.listFromJson(idListJsonStr,String.class);
			FileParser fileParser = new FileParser();
			fileParser.reparseIdList(esClient, index, idList);
		} catch (Exception e) {
			log.error("Error occurred", e);
		}
	}

	private static void restartSinceHeight(String opReturnJsonPath, BufferedReader br, ElasticsearchClient esClient)  {
		log.info("Input the height that parsing begin with: ");
		long bestHeight;
		try{

			while (true) {
				String input = br.readLine();
				bestHeight = Long.parseLong(input);
				break;
			}
			manualRestartFromFile(esClient, opReturnJsonPath, bestHeight);
		}catch (Exception e){
			log.info("Input the number of the height:");
		}
	}

	private static void startNewParse(String opReturnJsonPath, BufferedReader br, ElasticsearchClient esClient)  {
		System.out.println("Start from 0, all indices will be deleted. Do you want? y or n:");
		try {
			String delete = br.readLine();
			if (delete.equals("y")) {
				System.out.println("Do you sure? y or n:");
				delete = br.readLine();
				if (delete.equals("y")) {

					System.out.println("Deleting indices...");
					deleteAllIndices(esClient);
					TimeUnit.SECONDS.sleep(3);

					// freer belongs to FchParser and is kept, but its FEIP fields are rebuilt
					// by this parse: clear them, or the replay refuses ops against stale state.
					System.out.println("Clearing FEIP fields on freer...");
					if (!IndicesFEIP.clearFreerFeipFields(esClient)) {
						System.out.println("Could not clear every freer document. Not parsing; see the log.");
						return;
					}

					System.out.println("Creating indices...");
					createAllIndices(esClient);
					TimeUnit.SECONDS.sleep(2);

					startNewFromFile(esClient, opReturnJsonPath);

				}
			}
		}catch (Exception e){
			log.error("Error occurred", e);
		}
	}

	private static void startNewFromFile(ElasticsearchClient esClient, String path) throws Exception {

		log.info("startNewFromFile.");

		FileParser fileParser = new FileParser();
		activeParser = fileParser;

		fileParser.setPath(path);
		fileParser.setFileName("opreturn0.byte");
		fileParser.setPointer(0);
		fileParser.setLastHeight(0);
		fileParser.setLastIndex(0);

		boolean isRollback = false;
		try {
			fileParser.parseFile(esClient, isRollback);
		} finally {
			activeParser = null;
		}
	}

	private static void restartFromFile(ElasticsearchClient esClient, String path)  {
		try {
			if (IndicesFEIP.lacksPersonalHistory(esClient)) return;
		IndicesFEIP.addNewMappings(esClient);
			FileParser.recoverInterruptedOp(esClient, path);
			ParseMark parseMark = FileParser.findLatestMark(esClient, null);

			if (parseMark == null) {
				log.error("No parse mark found in FEIP_MARK index. Use 'Start New Parse' instead.");
				return;
			}

			if (parseMark == null) throw new AssertionError();
			JsonUtils.printJson(parseMark);

			FileParser fileParser = new FileParser();
			activeParser = fileParser;

			fileParser.setPath(path);
			fileParser.setFileName(parseMark.getFileName());
			fileParser.setPointer(parseMark.getPointer());
			fileParser.setLength(parseMark.getLength());
			fileParser.setLastHeight(parseMark.getLastHeight());
			fileParser.setLastIndex(parseMark.getLastIndex());
			fileParser.setLastId(parseMark.getLastId());

			boolean isRollback = false;
			boolean error = fileParser.parseFile(esClient,isRollback);
			if(error)log.error("Error during restartFromFile");
		} catch (Exception e) {
			log.error("Error during restartFromFile",e);
		} finally {
			activeParser = null;
		}
		log.info("restartFromFile.");
	}

	private static void manualRestartFromFile(ElasticsearchClient esClient, String path, long height) throws Exception {

		if (IndicesFEIP.lacksPersonalHistory(esClient)) return;
		IndicesFEIP.addNewMappings(esClient);
		FileParser.recoverInterruptedOp(esClient, path);
		ParseMark parseMark = FileParser.findLatestMark(esClient, height);

		if (parseMark == null) {
			// Nothing was parsed at or below this height, so replay the files from the start after
			// rolling back everything above it. Resuming from the latest mark instead, as this used
			// to, skipped every op between the requested height and that mark.
			log.info("No parse mark at or below height {}. Replaying from {}.", height, FileParser.FIRST_OP_FILE);
			parseMark = new ParseMark();
			parseMark.setFileName(FileParser.FIRST_OP_FILE);
			parseMark.setPointer(0);
			parseMark.setLength(0);
			parseMark.setLastHeight(height);
			parseMark.setLastIndex(0);
		}

		FileParser fileParser = new FileParser();
		activeParser = fileParser;

		fileParser.setPath(path);
		if (null == parseMark) throw new AssertionError();
		fileParser.setFileName(parseMark.getFileName());
		fileParser.setPointer(parseMark.getPointer());
		fileParser.setLength(parseMark.getLength());
		fileParser.setLastHeight(parseMark.getLastHeight());
		fileParser.setLastIndex(parseMark.getLastIndex());
		fileParser.setLastId(parseMark.getLastId());

		boolean isRollback = true;

		try {
			boolean error = fileParser.parseFile(esClient, isRollback);
			if (error) log.error("Error during manualRestartFromFile");
		} finally {
			activeParser = null;
		}

		log.info("manualRestartFromFile");

	}
}

