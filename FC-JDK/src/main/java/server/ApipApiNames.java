package server;

import java.util.ArrayList;
import java.util.List;

public class ApipApiNames {
    public static List<String> apiList = new ArrayList<>();
    public static String[] apipAPIs;
    public static ArrayList<String> freeApiList = new ArrayList<>();

    public static final String VERSION_1 ="v1";
    public static final String VERSION_2 ="v2";
    public static final String SN_0 = "sn0";
    public static final String SN_1 = "sn1";
    public static final String SN_2 = "sn2";
    public static final String SN_3 = "sn3";
    public static final String SN_4 = "sn4";
    public static final String SN_5 = "sn5";
    public static final String SN_6 = "sn6";
    public static final String SN_7 = "sn7";
    public static final String SN_8 = "sn8";
    public static final String SN_9 = "sn9";
    public static final String SN_10 = "sn10";

    public static final String SN_11 = "sn11";
    public static final String SN_12 = "sn12";
    public static final String SN_13 = "sn13";
    public static final String SN_14 = "sn14";
    public static final String SN_15 = "sn15";
    public static final String SN_16 = "sn16";
    public static final String SN_17 = "sn17";
    public static final String SN_18 = "sn18";
    public static final String SN_19 = "sn19";
    public static final String SN_20 = "sn20";
    public static final String SN_21 = "sn21";
    public static final String SN_22 = "sn22";
    public static final String SN_23 = "sn23";
    public static final String SN_24 = "sn24";
    public static final String SN_25 = "sn25";
    public static final String SN_26 = "sn26";
    public static final String SN_27 = "sn27";
    public static final String SN_28 = "sn28";
    public static final String SN_29 = "sn29";
    public static final String SN_30 = "sn30";
    public static final String Carve = "carve";

    public static String[] openAPIs;
    public static String[] fcdslAPIs;
    public static String[] freeAPIs;
    public static String[] swapHallAPIs;
    public static String[] blockchainAPIs;
    public static String[] identityAPIs;
    public static String[] organizeAPIs;
    public static String[] constructAPIs;
    public static String[] personalAPIs;
    public static String[] publishAPIs;
    public static String[] financeAPIs;
    public static String[] walletAPIs;
    public static String[] cryptoAPIs;
    public static String[] endpointAPIs;

    public static final String SIGN_IN = "signIn";
    public static final String PING = "ping";
    public static final String SIGN_IN_ECC = "signInEcc";
    public static final String GENERAL = "general";
    public static final String ENTITY_BY_IDS = "entityByIds";
    public static final String ENTITY_SEARCH = "entitySearch";
    public static final String TOTALS = "totals";
    public static final String BLOCK_BY_IDS = "blockByIds";
    public static final String BLOCK_SEARCH = "blockSearch";
    public static final String BEST_BLOCK = "bestBlock";
    public static final String BLOCK_BY_HEIGHTS = "blockByHeights";
    public static final String CASH_BY_IDS = "cashByIds";
    public static final String GET_CASHES = "getCashes";
    public static final String CASH_SEARCH = "cashSearch";
    public static final String BALANCE_BY_IDS = "balanceByIds";

    public static final String TX_BY_IDS = "txByIds";
    public static final String TX_BY_FID = "txByFid";

    public static final String TX_SEARCH = "txSearch";
    public static final String OP_RETURN_BY_IDS = "opReturnByIds";
    public static final String OP_RETURN_SEARCH = "opReturnSearch";
    public static final String UNCONFIRMED = "unconfirmed";
    public static final String UNCONFIRMED_CASHES = "unconfirmedCashes";
    public static final String BLOCK_HAS_BY_IDS = "blockHasByIds";
    public static final String TX_HAS_BY_IDS = "TxHasByIds";
    public static final String CASH_VALID = "cashValid";
    public static final String GET_UTXO = "getUtxo";
    public static final String FID_BY_IDS = "fidByIds";
    public static final String FID_SEARCH = "fidSearch";
    public static final String FID_CID_SEEK = "fidCidSeek";
    public static final String NEW_OP_RETURN_BY_FIDS ="newOpReturnByFids";

    public static final String GET_FID_CID = "getFidCid";
    public static final String CID_INFO_BY_IDS = "cidInfoByIds";
    public static final String CID_BY_IDS = "cidByIds";
    public static final String CID_SEARCH = "cidSearch";
    public static final String CID_HISTORY = "cidHistory";
    public static final String CID_AVATAR_BY_IDS = "cidAvatarByIds";
    public static final String HOME_HISTORY = "homeHistory";
    public static final String NOTICE_FEE_HISTORY = "noticeFeeHistory";
    public static final String REPUTATION_HISTORY = "reputationHistory";
    public static final String NOBODY_SEARCH = "nobodySearch";
    public static final String CHECK_NOBODIES = "checkNobodies";
    public static final String MULTISIG_BY_IDS = "multisigByIds";
    public static final String MULTISIG_SEARCH = "multisigSearch";
    public static final String PROTOCOL_BY_IDS = "protocolByIds";
    public static final String PROTOCOL_SEARCH = "protocolSearch";
    public static final String PROTOCOL_OP_HISTORY = "protocolOpHistory";
    public static final String PROTOCOL_RATE_HISTORY = "protocolRateHistory";
    public static final String CODE_BY_IDS = "codeByIds";
    public static final String CODE_SEARCH = "codeSearch";
    public static final String CODE_OP_HISTORY = "codeOpHistory";
    public static final String CODE_RATE_HISTORY = "codeRateHistory";

    public static final String SERVICE_BY_IDS = "serviceByIds";
    public static final String GET_BEST_BLOCK = "getBestBlock";
    public static final String GET_SERVICES = "getServices";
    public static final String GET_SERVICE = "getService";
    public static final String GET_FREE_SERVICE = "getFreeService";
    public static final String SERVICE_SEARCH = "serviceSearch";
    public static final String SERVICE_OP_HISTORY = "serviceOpHistory";
    public static final String SERVICE_RATE_HISTORY = "serviceRateHistory";
    public static final String APP_BY_IDS = "appByIds";
    public static final String GET_APPS = "getApps";
    public static final String APP_SEARCH = "appSearch";
    public static final String APP_OP_HISTORY = "appOpHistory";
    public static final String APP_RATE_HISTORY = "appRateHistory";
    public static final String SQUARE_BY_IDS = "squareByIds";
    public static final String SQUARE_SEARCH = "squareSearch";
    public static final String SQUARE_MEMBERS = "squareMembers";
    public static final String MY_SQUARES = "mySquares";
    public static final String SQUARE_OP_HISTORY = "squareOpHistory";
    public static final String TEAM_BY_IDS = "teamByIds";
    public static final String TEAM_SEARCH = "teamSearch";
    public static final String TEAM_MEMBERS = "teamMembers";
    public static final String TEAM_EX_MEMBERS = "teamExMembers";
    public static final String TEAM_OTHER_PERSONS = "teamOtherPersons";
    public static final String MY_TEAMS = "myTeams";
    public static final String TEAM_OP_HISTORY = "teamOpHistory";
    public static final String TEAM_RATE_HISTORY = "teamRateHistory";
    public static final String CONTACT_BY_IDS = "contactByIds";
    public static final String CONTACT_SEARCH = "contactSearch";
    public static final String CONTACTS_DELETED = "contactsDeleted";
    public static final String SECRET_BY_IDS = "secretByIds";
    public static final String SECRET_SEARCH = "secretSearch";
    public static final String SECRETS_DELETED = "secretsDeleted";
    public static final String MAIL_BY_IDS = "mailByIds";
    public static final String MAIL_SEARCH = "mailSearch";
    public static final String MAILS_DELETED = "mailsDeleted";
    public static final String MAIL_THREAD = "mailThread";
    public static final String STATEMENT_BY_IDS = "statementByIds";
    public static final String STATEMENT_SEARCH = "statementSearch";
    public static final String ESSAY_BY_IDS = "essayByIds";
    public static final String ESSAY_SEARCH = "essaySearch";
    public static final String ESSAY_OP_HISTORY = "essayOpHistory";
    public static final String ESSAY_RATE_HISTORY = "essayRateHistory";
    public static final String REPORT_BY_IDS = "reportByIds";
    public static final String REPORT_SEARCH = "reportSearch";
    public static final String REPORT_OP_HISTORY = "reportOpHistory";
    public static final String REPORT_RATE_HISTORY = "reportRateHistory";
    public static final String PAPER_BY_IDS = "paperByIds";
    public static final String PAPER_SEARCH = "paperSearch";
    public static final String PAPER_OP_HISTORY = "paperOpHistory";
    public static final String PAPER_RATE_HISTORY = "paperRateHistory";
    public static final String BOOK_BY_IDS = "bookByIds";
    public static final String BOOK_SEARCH = "bookSearch";
    public static final String BOOK_OP_HISTORY = "bookOpHistory";
    public static final String BOOK_RATE_HISTORY = "bookRateHistory";
    public static final String REMARK_BY_IDS = "remarkByIds";
    public static final String REMARK_SEARCH = "remarkSearch";
    public static final String REMARK_OP_HISTORY = "remarkOpHistory";
    public static final String REMARK_RATE_HISTORY = "remarkRateHistory";
    public static final String PROOF_BY_IDS = "proofByIds";
    public static final String PROOF_SEARCH = "proofSearch";
    public static final String PROOF_HISTORY = "proofHistory";
    public static final String BOX_BY_IDS = "boxByIds";
    public static final String BOX_SEARCH = "boxSearch";
    public static final String BOX_HISTORY = "boxHistory";
    public static final String AVATARS = "avatars";
    public static final String GET_AVATAR = "getAvatar";
    public static final String DECODE_TX = "decodeTx";
    public static final String BROADCAST_TX = "broadcastTx";
    public static final String FEE_RATE = "feeRate";
    public static final String BROADCAST = "broadcast";
    public static final String GET_TOTALS = "getTotals";
    public static final String GET_PRICES = "getPrices";
    public static final String NID_SEARCH = "nidSearch";
    public static final String OID_BY_NIDS = "oidByNids";
    public static final String ENCRYPT = "encrypt";
    public static final String SHA_256 = "sha256";
    public static final String HEX_TO_BASE_58 = "hexToBase58";
    public static final String CHECK_SUM_4_HEX = "checkSum4Hex";
    public static final String SHA_256_X_2 = "sha256x2";
    public static final String SHA_256_HEX = "sha256Hex";
    public static final String RIPEMD_160_HEX = "ripemd160Hex";
    public static final String KECCAK_SHA_3_HEX = "keccakSha3Hex";
    public static final String SHA_256_X_2_HEX = "sha256x2Hex";
    public static final String VERIFY = "verify";
    public static final String OFF_LINE_TX = "offLineTx";
    public static final String ADDRESSES = "addresses";
    public static final String NEW_CASH_BY_FIDS = "newCashByFids";
    public static final String OP_RETURN_BY_FIDS = "opReturnByFids";
    public static final String NOBODY_BY_IDS ="nobodyByIds";

    public static final String SWAP_REGISTER ="swapRegister";
    public static final String SWAP_UPDATE ="swapUpdate";
    public static final String SWAP_STATE ="swapState";
    public static final String SWAP_LP ="swapLp";
    public static final String SWAP_PENDING ="swapPending";
    public static final String SWAP_FINISHED ="swapFinished";
    public static final String SWAP_PRICE ="swapPrice";
    public static final String SWAP_INFO ="swapInfo";

    public static final String MY_TOKENS = "myTokens";
    public static final String TOKEN_BY_IDS = "tokenByIds";
    public static final String TOKEN_HISTORY = "tokenHistory";
    public static final String TOKEN_HOLDERS_BY_IDS = "tokenHoldersByIds";
    public static final String TOKEN_HOLDER_SEARCH = "tokenHolderSearch";
    public static final String TOKEN_SEARCH = "tokenSearch";

    public static final String CIRCULATING = "circulating";
    public static final String RICHLIST = "richlist";
    public static final String FREECASH_INFO = "freecashInfo";
    public static final String TOTAL_SUPPLY = "totalSupply";

    public static final String CHAIN_INFO ="chainInfo";
    public static final String DIFFICULTY_HISTORY ="difficultyHistory";
    public static final String HASH_RATE_HISTORY ="hashRateHistory";
    public static final String BLOCK_TIME_HISTORY ="blockTimeHistory";
    public static final String NEW_ORDER = "newOrder";

    public static final String ARTWORK_BY_IDS = "artworkByIds";
    public static final String ARTWORK_SEARCH = "artworkSearch";
    public static final String ARTWORK_OP_HISTORY = "artworkOpHistory";
    public static final String ARTWORK_RATE_HISTORY = "artworkRateHistory";

    public static final String SOUND_BY_IDS = "soundByIds";
    public static final String SOUND_SEARCH = "soundSearch";
    public static final String SOUND_OP_HISTORY = "soundOpHistory";
    public static final String SOUND_RATE_HISTORY = "soundRateHistory";

    public static final String IMAGE_BY_IDS = "imageByIds";
    public static final String IMAGE_SEARCH = "imageSearch";
    public static final String IMAGE_OP_HISTORY = "imageOpHistory";
    public static final String IMAGE_RATE_HISTORY = "imageRateHistory";

    public static final String VIDEO_BY_IDS = "videoByIds";
    public static final String VIDEO_SEARCH = "videoSearch";
    public static final String VIDEO_OP_HISTORY = "videoOpHistory";
    public static final String VIDEO_RATE_HISTORY = "videoRateHistory";

    public static final String NEWS_BY_IDS = "newsByIds";
    public static final String NEWS_SEARCH = "newsSearch";

    static {
        openAPIs = new String[]{
                PING, GET_SERVICE, TOTALS
        };
        fcdslAPIs = new String[]{GENERAL, ENTITY_BY_IDS, ENTITY_SEARCH};

        blockchainAPIs = new String[]{
                BLOCK_SEARCH, BEST_BLOCK, BLOCK_BY_IDS, BLOCK_BY_HEIGHTS,
                CASH_SEARCH, CASH_BY_IDS,
                FID_SEARCH, FID_BY_IDS,
                OP_RETURN_SEARCH, OP_RETURN_BY_IDS,
                MULTISIG_SEARCH, MULTISIG_BY_IDS,CHECK_NOBODIES,
                TX_SEARCH, TX_BY_IDS, TX_BY_FID,
                CHAIN_INFO, BLOCK_TIME_HISTORY, DIFFICULTY_HISTORY, HASH_RATE_HISTORY
        };

        identityAPIs = new String[]{
                CID_SEARCH,CID_BY_IDS, CID_INFO_BY_IDS, CID_HISTORY,
                 FID_CID_SEEK, GET_FID_CID,
                NOBODY_SEARCH, NOBODY_BY_IDS,CHECK_NOBODIES,
                HOME_HISTORY, NOTICE_FEE_HISTORY, REPUTATION_HISTORY,
                NID_SEARCH, OID_BY_NIDS,
                GET_AVATAR, AVATARS, CID_AVATAR_BY_IDS
        };

        organizeAPIs = new String[]{
                SQUARE_SEARCH, SQUARE_BY_IDS, SQUARE_MEMBERS, SQUARE_OP_HISTORY, MY_SQUARES,
                TEAM_SEARCH, TEAM_BY_IDS, TEAM_MEMBERS, TEAM_EX_MEMBERS,
                TEAM_OP_HISTORY, TEAM_RATE_HISTORY, TEAM_OTHER_PERSONS, MY_TEAMS
        };

        constructAPIs = new String[]{
                PROTOCOL_SEARCH, PROTOCOL_BY_IDS, PROTOCOL_OP_HISTORY, PROTOCOL_RATE_HISTORY,
                CODE_SEARCH, CODE_BY_IDS, CODE_OP_HISTORY, CODE_RATE_HISTORY,
                SERVICE_SEARCH, SERVICE_BY_IDS, SERVICE_OP_HISTORY, SERVICE_RATE_HISTORY,
                APP_SEARCH, APP_BY_IDS, APP_OP_HISTORY, APP_RATE_HISTORY
        };

        personalAPIs = new String[]{
                BOX_SEARCH, BOX_BY_IDS, BOX_HISTORY,
                CONTACT_SEARCH, CONTACT_BY_IDS, CONTACTS_DELETED,
                SECRET_SEARCH, SECRET_BY_IDS, SECRETS_DELETED,
                MAIL_SEARCH, MAIL_BY_IDS, MAILS_DELETED, MAIL_THREAD
        };

        financeAPIs = new String[]{
                PROOF_SEARCH, PROOF_BY_IDS, PROOF_HISTORY,
                TOKEN_SEARCH, TOKEN_BY_IDS, TOKEN_HISTORY,
                TOKEN_HOLDER_SEARCH, TOKEN_HOLDERS_BY_IDS, MY_TOKENS
        };

        publishAPIs = new String[]{
                STATEMENT_SEARCH, STATEMENT_BY_IDS,
                ESSAY_SEARCH, ESSAY_BY_IDS, ESSAY_OP_HISTORY, ESSAY_RATE_HISTORY,
                REPORT_SEARCH, REPORT_BY_IDS, REPORT_OP_HISTORY, REPORT_RATE_HISTORY,
                PAPER_SEARCH, PAPER_BY_IDS, PAPER_OP_HISTORY, PAPER_RATE_HISTORY,
                BOOK_SEARCH, BOOK_BY_IDS, BOOK_OP_HISTORY, BOOK_RATE_HISTORY,
                REMARK_SEARCH, REMARK_BY_IDS, REMARK_OP_HISTORY, REMARK_RATE_HISTORY,
                ARTWORK_SEARCH, ARTWORK_BY_IDS, ARTWORK_OP_HISTORY, ARTWORK_RATE_HISTORY,
                SOUND_SEARCH, SOUND_BY_IDS, SOUND_OP_HISTORY, SOUND_RATE_HISTORY,
                IMAGE_SEARCH, IMAGE_BY_IDS, IMAGE_OP_HISTORY, IMAGE_RATE_HISTORY,
                VIDEO_SEARCH, VIDEO_BY_IDS, VIDEO_OP_HISTORY, VIDEO_RATE_HISTORY,
                NEWS_SEARCH, NEWS_BY_IDS
        };

        walletAPIs = new String[]{
                BROADCAST_TX, DECODE_TX,
                CASH_VALID, BALANCE_BY_IDS,
                UNCONFIRMED, UNCONFIRMED_CASHES, FEE_RATE,
                OFF_LINE_TX
        };

        cryptoAPIs = new String[]{
                ADDRESSES,
                ENCRYPT, VERIFY,
                SHA_256, SHA_256_X_2, SHA_256_HEX, SHA_256_X_2_HEX,
                RIPEMD_160_HEX, KECCAK_SHA_3_HEX,
                CHECK_SUM_4_HEX, HEX_TO_BASE_58
        };
        endpointAPIs = new String[]{
                NEW_CASH_BY_FIDS,
                NEW_OP_RETURN_BY_FIDS
        };

        apiList.addAll(java.util.List.of(openAPIs));
        apiList.addAll(java.util.List.of(blockchainAPIs));
        apiList.addAll(java.util.List.of(identityAPIs));
        apiList.addAll(java.util.List.of(organizeAPIs));
        apiList.addAll(java.util.List.of(constructAPIs));
        apiList.addAll(java.util.List.of(personalAPIs));
        apiList.addAll(java.util.List.of(publishAPIs));
        apiList.addAll(java.util.List.of(financeAPIs));
        apiList.addAll(java.util.List.of(walletAPIs));
        apiList.addAll(java.util.List.of(cryptoAPIs));
        apiList.addAll(java.util.List.of(endpointAPIs));

        apipAPIs = apiList.toArray(new String[0]);


        endpointAPIs = new String[]{
                TOTAL_SUPPLY, CIRCULATING, RICHLIST, FREECASH_INFO
        };

        freeAPIs = new String[]{
                PING, CHAIN_INFO, GET_SERVICE, FID_CID_SEEK, GET_FID_CID, GET_AVATAR, CASH_VALID, BROADCAST
        };

        freeApiList.add(ApipApiNames.GET_BEST_BLOCK);
        freeApiList.add(ApipApiNames.GET_FREE_SERVICE);
        freeApiList.add(ApipApiNames.GET_AVATAR);
        freeApiList.add(ApipApiNames.GET_TOTALS);
        freeApiList.add(ApipApiNames.GET_PRICES);
        freeApiList.add(ApipApiNames.GET_APPS);
        freeApiList.add(ApipApiNames.GET_CASHES);
        freeApiList.add(ApipApiNames.GET_FID_CID);
        freeApiList.add(ApipApiNames.GET_SERVICES);



        swapHallAPIs = new String[]{
                SWAP_REGISTER, SWAP_UPDATE, SWAP_STATE,
                SWAP_LP, SWAP_PENDING, SWAP_FINISHED,
                SWAP_PRICE, SWAP_INFO, SWAP_INFO
        };

    }
}
