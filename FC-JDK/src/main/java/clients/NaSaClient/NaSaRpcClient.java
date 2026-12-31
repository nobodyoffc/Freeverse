package clients.NaSaClient;

import constants.Constants;
import core.crypto.KeyTools;
import data.fchData.Cash;
import data.nasa.TransactionRPC;
import data.nasa.UTXO;
import utils.*;
import data.nasa.TransactionBrief;
import com.google.gson.Gson;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static clients.NaSaClient.NasaRpcNames.*;
import static utils.StringUtils.isBase64;


public class NaSaRpcClient {
    String url;
    String username;
    String password;
    String bestBlockId;
    long bestHeight;

    public NaSaRpcClient(String url, String username, String password) {
        this.url = url;
        this.username = username;
        this.password = password;
    }

    public NaSaRpcClient(String url, String username, byte[] password) {
        this.url = url;
        this.username = username;
        this.password = new String(password,StandardCharsets.UTF_8);
    }

    public boolean freshBestBlock(){
        BlockchainInfo blockchainInfo = getBlockchainInfo();
        if(blockchainInfo==null) return false;
        // `blocks` is the height of the best block, not a count.
        this.bestHeight = blockchainInfo.getBlocks();
        this.bestBlockId = blockchainInfo.getBestblockhash();
        return true;
    }



    public String createRawTransactionFch(String toAddr, double amount, String opreturn) {
        CreateRawTransactionParamsFch createRawTransactionParams = new CreateRawTransactionParamsFch(toAddr, amount, opreturn);
        RpcRequest jsonRPC2Request = new RpcRequest(CREATERAWTRANSACTION, createRawTransactionParams.toParams());
        Object result = RpcRequest.requestRpc(url, username, password, "listSinceBlock", jsonRPC2Request);
        return (String) result;
    }

    public String createRawTransactionDoge(String toAddr, double amount, String opreturn) {
        CreateRawTransactionParamsDoge createRawTransactionParams = new CreateRawTransactionParamsDoge(toAddr, amount, opreturn);
        RpcRequest jsonRPC2Request = new RpcRequest(CREATERAWTRANSACTION, createRawTransactionParams.toParams());
        Object result = RpcRequest.requestRpc(url, username, password, "listSinceBlock", jsonRPC2Request);
        return (String) result;
    }
    private static class CreateRawTransactionParamsFch {
        private List<CreateRawTransactionParamsFch.Input> inputs;
        private List<Map<String, Object>> outputs; // addr:amount or data:hex
        private String lockTime;

        public CreateRawTransactionParamsFch(String addr, double amount, String opreturn) {
            this.inputs = new ArrayList<CreateRawTransactionParamsFch.Input>();
            this.outputs = new ArrayList<>();
            Map<String, Object> output1 = new HashMap<>();
            output1.put(addr, amount);
            outputs.add(output1);
            if (opreturn != null && !opreturn.isBlank()) {
                Map<String, Object> output2 = new HashMap<>();
                output2.put("data", Hex.toHex(opreturn.getBytes()));
                outputs.add(output2);
            }
        }

        public CreateRawTransactionParamsFch(List<CreateRawTransactionParamsFch.Input> inputs, List<Map<String, Object>> outputs, String lockTime) {
            this.inputs = inputs;
            this.outputs = outputs;
            this.lockTime = lockTime;
        }
        public List<CreateRawTransactionParamsFch.Input> getInputs() {
            return inputs;
        }

        public void setInputs(List<CreateRawTransactionParamsFch.Input> inputs) {
            this.inputs = inputs;
        }

        public List<Map<String, Object>> getOutputs() {
            return outputs;
        }

        public void setOutputs(List<Map<String, Object>> outputs) {
            this.outputs = outputs;
        }

        public String getLockTime() {
            return lockTime;
        }

        public void setLockTime(String lockTime) {
            this.lockTime = lockTime;
        }

        public Object[] toParams() {
            List<Object> objects = new ArrayList<>();
            objects.add(inputs);
            objects.add(outputs);
            if (lockTime != null) {
                objects.add(Long.parseLong(lockTime));
            }

            Object[] params = objects.toArray();
            return params;
        }

        public String toJson() {
            return new Gson().toJson(toParams());
        }

        public static class Input {
            private String txid;
            private int vout;
            private Integer sequence; // Optional, represented as Integer to allow null value

            public Input(String txid, int vout) {
                this.txid = txid;
                this.vout = vout;
            }

            public Input(String txid, int vout, Integer sequence) {
                this.txid = txid;
                this.vout = vout;
                this.sequence = sequence;
            }

            public String getTxid() {
                return txid;
            }

            public void setTxid(String txid) {
                this.txid = txid;
            }

            public int getVout() {
                return vout;
            }

            public void setVout(int vout) {
                this.vout = vout;
            }

            public Integer getSequence() {
                return sequence;
            }

            public void setSequence(Integer sequence) {
                this.sequence = sequence;
            }
        }
    }

    private static class CreateRawTransactionParamsDoge {
        private List<CreateRawTransactionParamsDoge.Input> inputs;
        private Map<String, Object> outputs; // addr:amount or data:hex
        private String lockTime;
        public CreateRawTransactionParamsDoge(String addr, double amount, String opreturn) {
            this.inputs = new ArrayList<>();
            this.outputs = new HashMap<>();
            outputs.put(addr, amount);
            if (opreturn != null && !opreturn.isBlank()) {
                outputs.put("data", Hex.toHex(opreturn.getBytes()));
            }
        }

        public CreateRawTransactionParamsDoge(List<CreateRawTransactionParamsDoge.Input> inputs, Map<String, Object> outputs, String lockTime) {
            this.inputs = inputs;
            this.outputs = outputs;
            this.lockTime = lockTime;
        }

        public List<CreateRawTransactionParamsDoge.Input> getInputs() {
            return inputs;
        }

        public void setInputs(List<CreateRawTransactionParamsDoge.Input> inputs) {
            this.inputs = inputs;
        }

        public Map<String, Object> getOutputs() {
            return outputs;
        }

        public void setOutputs(Map<String, Object> outputs) {
            this.outputs = outputs;
        }

        public String getLockTime() {
            return lockTime;
        }

        public void setLockTime(String lockTime) {
            this.lockTime = lockTime;
        }

        public Object[] toParams() {
            List<Object> objects = new ArrayList<>();
            objects.add(inputs);
            objects.add(outputs);
            if (lockTime != null) {
                objects.add(Long.parseLong(lockTime));
            }

            Object[] params = objects.toArray();
            return params;
        }

        public String toJson() {
            return new Gson().toJson(toParams());
        }

        public class Input {
            private String txid;
            private int vout;
            private Integer sequence; // Optional, represented as Integer to allow null value

            public Input(String txid, int vout) {
                this.txid = txid;
                this.vout = vout;
            }

            public Input(String txid, int vout, Integer sequence) {
                this.txid = txid;
                this.vout = vout;
                this.sequence = sequence;
            }

            public String getTxid() {
                return txid;
            }

            public void setTxid(String txid) {
                this.txid = txid;
            }

            public int getVout() {
                return vout;
            }

            public void setVout(int vout) {
                this.vout = vout;
            }

            public Integer getSequence() {
                return sequence;
            }

            public void setSequence(Integer sequence) {
                this.sequence = sequence;
            }
        }
    }

    public double estimateFee(){
        return estimateFee(null);
    }

    public double estimateFee(Integer nBlocks){
        Object[] params=null;
        if(nBlocks!=null)params = new Object[]{nBlocks};
        RpcRequest jsonRPC2Request = new RpcRequest(ESTIMATE_FEE, params);
        JsonUtils.printJson(jsonRPC2Request);
        return (double) RpcRequest.requestRpc(url, username, password, ESTIMATE_FEE, jsonRPC2Request);
    }

    /**
     * The fee rate for a transaction that is sent now, in FCH per 1000 bytes: the estimate of the node, or
     * the minimum of its mempool if it has no estimates. Null if the node gives neither.
     */
    @Nullable
    public Double feeRate() {
        // Without parameters: the C++ node refuses a number of blocks.
        Object estimate = RpcRequest.requestRpc(url, username, password, ESTIMATE_FEE, new RpcRequest(ESTIMATE_FEE, null));
        Double rate = positive(estimate);
        if (rate != null) return Math.max(rate, Constants.MIN_FEE_RATE);
        Object info = RpcRequest.requestRpc(url, username, password, GETMEMPOOLINFO, new RpcRequest(GETMEMPOOLINFO, null));
        rate = info instanceof Map<?, ?> map ? positive(map.get("mempoolminfee")) : null;
        return rate == null ? null : Math.max(rate, Constants.MIN_FEE_RATE);
    }

    /** A number, or a string of one, above 0. Null for anything else, such as the text of an RPC error. */
    @Nullable
    private static Double positive(Object value) {
        double number;
        if (value instanceof Number n) number = n.doubleValue();
        else if (value instanceof String s) {
            try {
                number = Double.parseDouble(s);
            } catch (NumberFormatException e) {
                return null;
            }
        } else return null;
        return number > 0 && Double.isFinite(number) ? number : null;
    }

    public ResultEstimateSmartFee estimateSmartFee(Integer nBlocks){
        Object[] params = new Object[]{nBlocks};
        RpcRequest jsonRPC2Request = new RpcRequest(NasaRpcNames.ESTIMATE_SMART_FEE, params);
        JsonUtils.printJson(jsonRPC2Request);
        Object result1 = RpcRequest.requestRpc(url, username, password, NasaRpcNames.ESTIMATE_SMART_FEE, jsonRPC2Request);
        Gson gson = new Gson();
        return gson.fromJson(gson.toJson(result1), ResultEstimateSmartFee.class);
    }
    public static class ResultEstimateSmartFee {
        private double feerate;
        private long blocks;
        public double getFeerate() {
            return feerate;
        }

        public void setFeerate(double feerate) {
            this.feerate = feerate;
        }

        public long getBlocks() {
            return blocks;
        }

        public void setBlocks(long blocks) {
            this.blocks = blocks;
        }
    }
    public ResultFundRawTransaction fundRawTransaction(String changeAddr, String rawTxHex, boolean includeWatchOnly, boolean receiverPayFee) {
        ArrayList<Integer> feePayBy = null;
        if (receiverPayFee) {
            feePayBy = new ArrayList<>();
            feePayBy.add(0);
        }
        FundRawTransactionParams fundRawTransactionParams = new FundRawTransactionParams(changeAddr, rawTxHex, includeWatchOnly, feePayBy);
        RpcRequest jsonRPC2Request = new RpcRequest(FUNDRAWTRANSACTION, fundRawTransactionParams.toParams());
        Object result = RpcRequest.requestRpc(url, username, password, FUNDRAWTRANSACTION, jsonRPC2Request);
        Gson gson = new Gson();
        return gson.fromJson(gson.toJson(result), ResultFundRawTransaction.class);
    }
    public ResultFundRawTransaction fundRawTransaction(String rawTxHex) {
        FundRawTransactionParams fundRawTransactionParams = new FundRawTransactionParams(rawTxHex);
        RpcRequest jsonRPC2Request = new RpcRequest(FUNDRAWTRANSACTION, fundRawTransactionParams.toParams());
        Object result = RpcRequest.requestRpc(url, username, password, FUNDRAWTRANSACTION, jsonRPC2Request);
        Gson gson = new Gson();
        return gson.fromJson(gson.toJson(result ), ResultFundRawTransaction.class);
    }
    private static class FundRawTransactionParams {
        private String rawTxHex;
        private Options options;

        public FundRawTransactionParams(String changeAddr, String rawTxHex, boolean includeWatchOnly, ArrayList<Integer> feePayBy) {
            this.rawTxHex = rawTxHex;
            this.options = new Options();
            options.setChangeAddress(changeAddr);
            options.setIncludeWatching(includeWatchOnly);
            options.setSubtractFeeFromOutputs(feePayBy);
            options.setChangePosition(1);
        }

        public FundRawTransactionParams() {
        }

        public FundRawTransactionParams(String rawTxHex) {
            this.rawTxHex = rawTxHex;
        }

        public Object[] toParams() {
            List<Object> objects = new ArrayList<>();
            objects.add(rawTxHex);
            if (options != null) {
                objects.add(options);
            }

            Object[] params = objects.toArray();
            JsonUtils.printJson(params);
            return params;
        }

        public String toJson() {
            return new Gson().toJson(toParams());
        }

    }
    public static class Options {
        private String changeAddress;
        private Integer changePosition;
        private boolean includeWatching;
        private boolean lockUnspents;
        private Double feeRate;
        private List<Integer> subtractFeeFromOutputs; //[vout_index,...] The fee will be equally deducted from the amount of each specified output.

        public Options(String changeAddress, boolean includeWatching, ArrayList<Integer> subtractFeeFromOutputs) {
            // Set default values
            this.changeAddress = changeAddress;
            this.includeWatching = includeWatching;
            if (subtractFeeFromOutputs != null) this.subtractFeeFromOutputs = subtractFeeFromOutputs;
        }

        public Options() {
        }

        // Add getters and setters for each field

        public String getChangeAddress() {
            return changeAddress;
        }

        public void setChangeAddress(String changeAddress) {
            this.changeAddress = changeAddress;
        }

        public Integer getChangePosition() {
            return changePosition;
        }

        public void setChangePosition(Integer changePosition) {
            this.changePosition = changePosition;
        }

        public boolean isIncludeWatching() {
            return includeWatching;
        }

        public void setIncludeWatching(boolean includeWatching) {
            this.includeWatching = includeWatching;
        }

        public boolean isLockUnspents() {
            return lockUnspents;
        }

        public void setLockUnspents(boolean lockUnspents) {
            this.lockUnspents = lockUnspents;
        }

        public Double getFeeRate() {
            return feeRate;
        }

        public void setFeeRate(Double feeRate) {
            this.feeRate = feeRate;
        }

        public List<Integer> getSubtractFeeFromOutputs() {
            return subtractFeeFromOutputs;
        }

        public void setSubtractFeeFromOutputs(List<Integer> subtractFeeFromOutputs) {
            this.subtractFeeFromOutputs = subtractFeeFromOutputs;
        }
    }
    public static class ResultFundRawTransaction {
        private String hex;
        private double fee;
        private int changePosition;

        public ResultFundRawTransaction() {
            // Default constructor
        }

        public ResultFundRawTransaction(String hex, double fee, int changePosition) {
            this.hex = hex;
            this.fee = fee;
            this.changePosition = changePosition;
        }

        // Add getters and setters for each field

        public String getHex() {
            return hex;
        }

        public void setHex(String hex) {
            this.hex = hex;
        }

        public double getFee() {
            return fee;
        }

        public void setFee(double fee) {
            this.fee = fee;
        }

        public int getChangePosition() {
            return changePosition;
        }

        public void setChangePosition(int changePosition) {
            this.changePosition = changePosition;
        }

    }


    public double balance(String minConf, boolean includeWatchOnly){
        GetBalanceParams params = new GetBalanceParams("*", minConf, includeWatchOnly);
        RpcRequest jsonRPC2Request = new RpcRequest(GETBALANCE, params.toParams());
        Object result = RpcRequest.requestRpc(url, username, password, "listSinceBlock", jsonRPC2Request);
        if (result == null) throw new RuntimeException("Getting balance for RPC wrong.");
        return (double) result;
    }
    private static class GetBalanceParams {
        private String block;
        private String minconf;
        private boolean includeWatchOnly = false;

        public GetBalanceParams(String block) {
            this.block = block;
        }

        public GetBalanceParams(String block, String minconf, boolean includeWatchOnly) {
            this.block = block;
            this.minconf = minconf;
            this.includeWatchOnly = includeWatchOnly;
        }

        public Object[] toParams() {
            List<Object> objects = new ArrayList<>();
            objects.add("*");
            if (minconf != null) {
                objects.add(Long.parseLong(minconf));
                if (includeWatchOnly) objects.add(includeWatchOnly);
            }

            Object[] params = objects.toArray();
            JsonUtils.printJson(params);
            return params;
        }

        public String toJson() {
            return new Gson().toJson(toParams());
        }

        public String getBlock() {
            return block;
        }

        public void setBlock(String block) {
            this.block = block;
        }

        public String getMinconf() {
            return minconf;
        }

        public void setMinconf(String minconf) {
            this.minconf = minconf;
        }

        public boolean isIncludeWatchOnly() {
            return includeWatchOnly;
        }

        public void setIncludeWatchOnly(boolean includeWatchOnly) {
            this.includeWatchOnly = includeWatchOnly;
        }
    }

    public BlockchainInfo getBlockchainInfo(){
        RpcRequest jsonRPC2Request = new RpcRequest(GETBLOCKCHAININFO, null);
        Object result = RpcRequest.requestRpc(url, username, password, "getBlockchainInfo", jsonRPC2Request);
        return ObjectUtils.objectToClass(result,BlockchainInfo.class);//BlockchainInfo.makeBlockchainInfo(result);
    }
    public static class BlockchainInfo {
        private String chain;
        private long blocks;
        private long headers;
        private String bestblockhash;
        private double difficulty;
        private int mediantime;
        private double verificationprogress;
        private boolean initialblockdownload;
        private String chainwork;
        private long size_on_disk;
        private boolean pruned;
        private List<BlockchainInfo.Softfork> softforks;
        private BlockchainInfo.Bip9Softfork bip9_softforks;
        private String warnings;

//        private static BlockchainInfo makeBlockchainInfo(Object res) {
//            Gson gson = new Gson();
//            return gson.fromJson(gson.toJson(res), BlockchainInfo.class);
//        }

        public String getChain() {
            return chain;
        }

        public void setChain(String chain) {
            this.chain = chain;
        }

        public long getBlocks() {
            return blocks;
        }

        public void setBlocks(long blocks) {
            this.blocks = blocks;
        }

        public long getHeaders() {
            return headers;
        }

        public void setHeaders(long headers) {
            this.headers = headers;
        }

        public String getBestblockhash() {
            return bestblockhash;
        }

        public void setBestblockhash(String bestblockhash) {
            this.bestblockhash = bestblockhash;
        }

        public double getDifficulty() {
            return difficulty;
        }

        public void setDifficulty(double difficulty) {
            this.difficulty = difficulty;
        }

        public int getMediantime() {
            return mediantime;
        }

        public void setMediantime(int mediantime) {
            this.mediantime = mediantime;
        }

        public double getVerificationprogress() {
            return verificationprogress;
        }

        public void setVerificationprogress(double verificationprogress) {
            this.verificationprogress = verificationprogress;
        }

        public boolean isInitialblockdownload() {
            return initialblockdownload;
        }

        public void setInitialblockdownload(boolean initialblockdownload) {
            this.initialblockdownload = initialblockdownload;
        }

        public String getChainwork() {
            return chainwork;
        }

        public void setChainwork(String chainwork) {
            this.chainwork = chainwork;
        }

        public long getSize_on_disk() {
            return size_on_disk;
        }

        public void setSize_on_disk(long size_on_disk) {
            this.size_on_disk = size_on_disk;
        }

        public boolean isPruned() {
            return pruned;
        }

        public void setPruned(boolean pruned) {
            this.pruned = pruned;
        }

        public List<BlockchainInfo.Softfork> getSoftforks() {
            return softforks;
        }

        public void setSoftforks(List<BlockchainInfo.Softfork> softforks) {
            this.softforks = softforks;
        }

        public BlockchainInfo.Bip9Softfork getBip9_softforks() {
            return bip9_softforks;
        }

        public void setBip9_softforks(BlockchainInfo.Bip9Softfork bip9_softforks) {
            this.bip9_softforks = bip9_softforks;
        }

        public String getWarnings() {
            return warnings;
        }

        public void setWarnings(String warnings) {
            this.warnings = warnings;
        }

        public static class Softfork {
            private String id;
            private int version;
            private BlockchainInfo.Reject reject;

            public String getId() {
                return id;
            }

            public void setId(String id) {
                this.id = id;
            }

            public int getVersion() {
                return version;
            }

            public void setVersion(int version) {
                this.version = version;
            }

            public BlockchainInfo.Reject getReject() {
                return reject;
            }

            public void setReject(BlockchainInfo.Reject reject) {
                this.reject = reject;
            }
        }

        public static class Reject {
            private boolean status;

            public boolean isStatus() {
                return status;
            }

            public void setStatus(boolean status) {
                this.status = status;
            }
        }

        public static class Bip9Softfork {
            private BlockchainInfo.Csv csv;

            public BlockchainInfo.Csv getCsv() {
                return csv;
            }

            public void setCsv(BlockchainInfo.Csv csv) {
                this.csv = csv;
            }
        }

        public static class Csv {
            private String status;
            private long startTime;
            private long timeout;
            private int since;

            public String getStatus() {
                return status;
            }

            public void setStatus(String status) {
                this.status = status;
            }

            public long getStartTime() {
                return startTime;
            }

            public void setStartTime(long startTime) {
                this.startTime = startTime;
            }

            public long getTimeout() {
                return timeout;
            }

            public void setTimeout(long timeout) {
                this.timeout = timeout;
            }

            public int getSince() {
                return since;
            }

            public void setSince(int since) {
                this.since = since;
            }
        }
    }
    public String blockHash(long height){
        RpcRequest jsonRPC2Request = new RpcRequest(GETBLOCKHASH, new Object[]{height});
        return (String) RpcRequest.requestRpc(url, username, password, GETBLOCKHASH, jsonRPC2Request);
    }

    public BlockHeader blockHeader(String blockId){
        RpcRequest jsonRPC2Request = new RpcRequest(GETBLOCKHEADER, new Object[]{blockId});
        Object result = RpcRequest.requestRpc(url, username, password, GETBLOCKHEADER, jsonRPC2Request);
        Gson gson = new Gson();
        return gson.fromJson(gson.toJson(result), BlockHeader.class);
    }

    public static class BlockHeader {

        private String hash;


        private int confirmations;

        private int height;


        private int version;


        private String versionHex;

        private String merkleroot;


        private long time;


        private long mediantime;


        private long nonce;


        private String bits;


        private double difficulty;


        private String chainwork;


        private String nextblockhash;

        // Add getters and setters for each field

        // You can also override toString() for debugging purposes

        @Override
        public String toString() {
            return "BlockInfo{" +
                    "hash='" + hash + '\'' +
                    ", confirmations=" + confirmations +
                    ", height=" + height +
                    ", version=" + version +
                    ", versionHex='" + versionHex + '\'' +
                    ", merkleroot='" + merkleroot + '\'' +
                    ", time=" + time +
                    ", mediantime=" + mediantime +
                    ", nonce=" + nonce +
                    ", bits='" + bits + '\'' +
                    ", difficulty=" + difficulty +
                    ", chainwork='" + chainwork + '\'' +
                    ", nextblockhash='" + nextblockhash + '\'' +
                    '}';
        }

        public String getHash() {
            return hash;
        }

        public void setHash(String hash) {
            this.hash = hash;
        }

        public int getConfirmations() {
            return confirmations;
        }

        public void setConfirmations(int confirmations) {
            this.confirmations = confirmations;
        }

        public int getHeight() {
            return height;
        }

        public void setHeight(int height) {
            this.height = height;
        }

        public int getVersion() {
            return version;
        }

        public void setVersion(int version) {
            this.version = version;
        }

        public String getVersionHex() {
            return versionHex;
        }

        public void setVersionHex(String versionHex) {
            this.versionHex = versionHex;
        }

        public String getMerkleroot() {
            return merkleroot;
        }

        public void setMerkleroot(String merkleroot) {
            this.merkleroot = merkleroot;
        }

        public long getTime() {
            return time;
        }

        public void setTime(long time) {
            this.time = time;
        }

        public long getMediantime() {
            return mediantime;
        }

        public void setMediantime(long mediantime) {
            this.mediantime = mediantime;
        }

        public long getNonce() {
            return nonce;
        }

        public void setNonce(long nonce) {
            this.nonce = nonce;
        }

        public String getBits() {
            return bits;
        }

        public void setBits(String bits) {
            this.bits = bits;
        }

        public double getDifficulty() {
            return difficulty;
        }

        public void setDifficulty(double difficulty) {
            this.difficulty = difficulty;
        }

        public String getChainwork() {
            return chainwork;
        }

        public void setChainwork(String chainwork) {
            this.chainwork = chainwork;
        }

        public String getNextblockhash() {
            return nextblockhash;
        }

        public void setNextblockhash(String nextblockhash) {
            this.nextblockhash = nextblockhash;
        }
    }
    public String getRawTx(String txId){
        RpcRequest jsonRPC2Request = new RpcRequest(GETRAWTRANSACTION, new Object[]{txId});
        Object result = RpcRequest.requestRpc(url, username, password, GETRAWTRANSACTION, jsonRPC2Request);
        if(result==null)return null;
        return (String) result;
    }
    
    public String[] getRawMempoolIds(){
        Object result = getRawMempool(url,false,username,password);
        if(result==null)return null;
        Gson gson = new Gson();
        return gson.fromJson(gson.toJson(result),String[].class);
    }

    public Map<String, TxInMempool> getRawMempoolTxs(){
        Object result = getRawMempool(url,true,username,password);
        return ObjectUtils.objectToMap(result,String.class, TxInMempool.class);
    }

    private Object getRawMempool(String url, boolean verbose,String username, String password) {
        RpcRequest jsonRPC2Request = new RpcRequest(GETRAWMEMPOOL, new Object[]{verbose});
        return RpcRequest.requestRpc(url, username, password, GETRAWMEMPOOL, jsonRPC2Request);
    }

    private MempoolInfo getMempoolInfo(String url, boolean verbose,String username, String password) {
        RpcRequest jsonRPC2Request = new RpcRequest(GETMEMPOOLINFO, new Object[]{verbose});
        Object result = RpcRequest.requestRpc(url, username, password, GETMEMPOOLINFO, jsonRPC2Request);
        return ObjectUtils.objectToClass(result, MempoolInfo.class);
    }

    public static class MempoolInfo {
        private int size;
        private long bytes;
        private long usage;
        private long maxmempool;
        private double mempoolminfee;
        private double minrelaytxfee;

        public int getSize() {
            return size;
        }

        public void setSize(int size) {
            this.size = size;
        }

        public long getBytes() {
            return bytes;
        }

        public void setBytes(long bytes) {
            this.bytes = bytes;
        }

        public long getUsage() {
            return usage;
        }

        public void setUsage(long usage) {
            this.usage = usage;
        }

        public long getMaxmempool() {
            return maxmempool;
        }

        public void setMaxmempool(long maxmempool) {
            this.maxmempool = maxmempool;
        }

        public double getMempoolminfee() {
            return mempoolminfee;
        }

        public void setMempoolminfee(double mempoolminfee) {
            this.mempoolminfee = mempoolminfee;
        }

        public double getMinrelaytxfee() {
            return minrelaytxfee;
        }

        public void setMinrelaytxfee(double minrelaytxfee) {
            this.minrelaytxfee = minrelaytxfee;
        }
    }

    public static class TxInMempool {
        private long size;
        private double fee;
        private double modifiedfee;
        private long time;
        private long height;
        private double startingpriority;
        private double currentpriority;
        private int descendantcount;
        private int descendantsize;
        private double descendantfees;
        private int ancestorcount;
        private long ancestorsize;
        private double ancestorfees;
        private List<String> depends;

        public long getSize() {
            return size;
        }

        public void setSize(long size) {
            this.size = size;
        }

        public double getFee() {
            return fee;
        }

        public void setFee(double fee) {
            this.fee = fee;
        }

        public double getModifiedfee() {
            return modifiedfee;
        }

        public void setModifiedfee(double modifiedfee) {
            this.modifiedfee = modifiedfee;
        }

        public long getTime() {
            return time;
        }

        public void setTime(long time) {
            this.time = time;
        }

        public long getHeight() {
            return height;
        }

        public void setHeight(long height) {
            this.height = height;
        }

        public double getStartingpriority() {
            return startingpriority;
        }

        public void setStartingpriority(double startingpriority) {
            this.startingpriority = startingpriority;
        }

        public double getCurrentpriority() {
            return currentpriority;
        }

        public void setCurrentpriority(double currentpriority) {
            this.currentpriority = currentpriority;
        }

        public int getDescendantcount() {
            return descendantcount;
        }

        public void setDescendantcount(int descendantcount) {
            this.descendantcount = descendantcount;
        }

        public int getDescendantsize() {
            return descendantsize;
        }

        public void setDescendantsize(int descendantsize) {
            this.descendantsize = descendantsize;
        }

        public double getDescendantfees() {
            return descendantfees;
        }

        public void setDescendantfees(double descendantfees) {
            this.descendantfees = descendantfees;
        }

        public int getAncestorcount() {
            return ancestorcount;
        }

        public void setAncestorcount(int ancestorcount) {
            this.ancestorcount = ancestorcount;
        }

        public long getAncestorsize() {
            return ancestorsize;
        }

        public void setAncestorsize(long ancestorsize) {
            this.ancestorsize = ancestorsize;
        }

        public double getAncestorfees() {
            return ancestorfees;
        }

        public void setAncestorfees(double ancestorfees) {
            this.ancestorfees = ancestorfees;
        }

        public List<String> getDepends() {
            return depends;
        }

        public void setDepends(List<String> depends) {
            this.depends = depends;
        }
    }
    
    public TransactionRPC getTransaction(String txId, boolean includeWatchOnly){
        TransactionParams txParams = new TransactionParams(txId, includeWatchOnly);
        RpcRequest jsonRPC2Request = new RpcRequest(GETTRANSACTION, txParams.toParams());
        Object result = RpcRequest.requestRpc(url, username, password, "listSinceBlock", jsonRPC2Request);
        return ObjectUtils.objectToClass(result,TransactionRPC.class);
    }
    public static class TransactionParams {
        private String txId;
        private boolean includeWatchOnly;

        public TransactionParams(String txId, boolean includeWatchOnly) {
            this.txId = txId;
            this.includeWatchOnly = includeWatchOnly;
        }

        public TransactionParams(String block, String minconf, boolean includeWatchOnly) {
            this.txId = block;
            this.includeWatchOnly = includeWatchOnly;
        }

        public Object[] toParams() {
            List<Object> objects = new ArrayList<>();
            objects.add(txId);
            if (includeWatchOnly) objects.add(includeWatchOnly);
            Object[] params = objects.toArray();
            JsonUtils.printJson(params);
            return params;
        }

        public String toJson() {
            return new Gson().toJson(toParams());
        }

        public String getTxId() {
            return txId;
        }

        public void setTxId(String txId) {
            this.txId = txId;
        }

        public boolean isIncludeWatchOnly() {
            return includeWatchOnly;
        }

        public void setIncludeWatchOnly(boolean includeWatchOnly) {
            this.includeWatchOnly = includeWatchOnly;
        }
    }
    public ListSinceBlockResult listSinceBlock(String block, String minConf, boolean includeWatchOnly){
        ListSinceBlockParams listSinceBlockParams = new ListSinceBlockParams(block, minConf, includeWatchOnly);
        RpcRequest jsonRPC2Request = new RpcRequest(LISTSINCEBLOCK, listSinceBlockParams.toParams());

        JsonUtils.printJson(jsonRPC2Request);

        Object result = RpcRequest.requestRpc(url, username, password, "listSinceBlock", jsonRPC2Request);
        ListSinceBlockResult listSinceBlockResult = ObjectUtils.objectToClass(result,ListSinceBlockResult.class);
        if (listSinceBlockResult != null && listSinceBlockResult.getTransactions() != null) {
            listSinceBlockResult.getTransactions().removeIf(tx -> tx.getConfirmations() < Integer.parseInt(minConf));
        }
        return listSinceBlockResult;
    }
    private static class ListSinceBlockParams {
        private String block;
        private String minconf;
        private boolean includeWatchOnly = false;

        public ListSinceBlockParams(String block) {
            this.block = block;
        }

        public ListSinceBlockParams(String block, String minconf, boolean includeWatchOnly) {
            this.block = block;
            this.minconf = minconf;
            this.includeWatchOnly = includeWatchOnly;
        }

        public Object[] toParams() {
            List<Object> objects = new ArrayList<>();
            objects.add(block);
            if (minconf != null) {
                objects.add(Long.parseLong(minconf));
                if (includeWatchOnly) objects.add(includeWatchOnly);
            }

            Object[] params = objects.toArray();
            JsonUtils.printJson(params);
            return params;
        }

        public String toJson() {
            return new Gson().toJson(toParams());
        }

        public String getBlock() {
            return block;
        }

        public void setBlock(String block) {
            this.block = block;
        }

        public String getMinconf() {
            return minconf;
        }

        public void setMinconf(String minconf) {
            this.minconf = minconf;
        }

        public boolean isIncludeWatchOnly() {
            return includeWatchOnly;
        }

        public void setIncludeWatchOnly(boolean includeWatchOnly) {
            this.includeWatchOnly = includeWatchOnly;
        }
    }
    public static class ListSinceBlockResult {
        private List<TransactionBrief> transactions;
        private String lastblock;

        public List<TransactionBrief> getTransactions() {
            return transactions;
        }

        public void setTransactions(List<TransactionBrief> transactions) {
            this.transactions = transactions;
        }

        public String getLastblock() {
            return lastblock;
        }

        public void setLastblock(String lastblock) {
            this.lastblock = lastblock;
        }
    }
    
    
    /** Pages of `listcashes`: the most that the node returns at once. */
    static final int CASH_PAGE = 1000;
    private static final int METHOD_NOT_FOUND = -32601;

    /**
     * The cashes that `fid` can spend now, from a node that has `listcashes` (freecashrust with -cashindex).
     * Like `listunspent`, it leaves out immature ones and those that the mempool spends. The best block of
     * this client becomes the one that the list belongs to.
     *
     * @param minConf the confirmations a cash needs. 0 adds those from transactions in the mempool that `fid`
     *                sent itself; one from somebody else may never get into a block. They have no birth height.
     * @return null if the node does not have this method
     * @throws IOException if the node reports another error
     */
    @Nullable
    public List<Cash> listCashes(String fid, long minConf) throws IOException {
        // A block between two pages moves cashes, so start again. Blocks are a minute apart.
        for (int attempt = 0; attempt < 5; attempt++) {
            Map<String, Cash> cashes = new LinkedHashMap<>();
            Map<String, Boolean> ownTxs = new HashMap<>();
            String bestBlockId = null;
            String after = null;
            while (true) {
                Object result = RpcRequest.requestRpc(url, username, password, LISTCASHES,
                        new RpcRequest(LISTCASHES, new Object[]{fid, CASH_PAGE, after, minConf == 0}));
                if (result instanceof String error) {
                    if (error.startsWith(METHOD_NOT_FOUND + ":")) return null;
                    throw new IOException(error);
                }
                if (!(result instanceof Map<?, ?>)) throw new IOException("listcashes returned nothing");
                CashPage page = new Gson().fromJson(new Gson().toJson(result), CashPage.class);
                if (bestBlockId == null) bestBlockId = page.bestBlockId;
                else if (!bestBlockId.equals(page.bestBlockId)) break;
                for (ListedCash listed : page.cashes) {
                    if (!listed.mature || listed.mempoolSpendTxId != null || listed.confirmations < minConf) continue;
                    if (listed.confirmations == 0
                            && !ownTxs.computeIfAbsent(listed.birthTxId, txId -> isSentBy(txId, fid))) continue;
                    cashes.put(listed.id, listed.toCash());
                }
                if (page.next == null) {
                    this.bestHeight = page.bestHeight;
                    this.bestBlockId = page.bestBlockId;
                    return new ArrayList<>(cashes.values());
                }
                after = page.next;
            }
        }
        throw new IOException("New blocks kept coming while the cashes were listed");
    }

    private static class CashPage {
        List<ListedCash> cashes;
        String next;
        long bestHeight;
        String bestBlockId;
    }

    private static class ListedCash {
        String id;
        String owner;
        long value;
        String lockScript;
        String birthTxId;
        int birthIndex;
        Long birthHeight;
        String birthBlockId;
        Long birthTime;
        Long cd;
        long confirmations;
        boolean mature;
        String mempoolSpendTxId;

        Cash toCash() {
            Cash cash = new Cash();
            cash.setId(id);
            cash.setOwner(owner);
            cash.setValue(value);
            cash.setLockScript(lockScript);
            // No issuer, not even for a coinbase: the wallet would apply its own maturity to it, which is not
            // the one of the node on every chain. The node has already checked it.
            cash.setBirthTxId(birthTxId);
            cash.setBirthIndex(birthIndex);
            cash.setBirthHeight(birthHeight);
            cash.setBirthBlockId(birthBlockId);
            cash.setBirthTime(birthTime);
            cash.setLastHeight(birthHeight);
            cash.setLastTime(birthTime);
            cash.setCd(cd);
            cash.setValid(true);
            return cash;
        }
    }

    /** True if the key of `fid` signed every input, so that nobody else can replace the transaction. */
    private boolean isSentBy(String txId, String fid) {
        Object tx = RpcRequest.requestRpc(url, username, password, GETRAWTRANSACTION,
                new RpcRequest(GETRAWTRANSACTION, new Object[]{txId, true}));
        if (!(tx instanceof Map<?, ?> map) || !(map.get("vin") instanceof List<?> inputs) || inputs.isEmpty()) return false;
        for (Object input : inputs) {
            if (!(input instanceof Map<?, ?> in) || !(in.get("scriptSig") instanceof Map<?, ?> script)
                    || !(script.get("hex") instanceof String hex)) return false;
            // An input of an ordinary address: a signature, then the public key of 33 bytes.
            byte[] bytes = Hex.fromHex(hex);
            int key = bytes.length - 33;
            if (key < 2 || bytes[key - 1] != 33 || (bytes[0] & 0xff) != key - 2) return false;
            String signer = KeyTools.pubkeyToFchAddr(Arrays.copyOfRange(bytes, key, bytes.length));
            // The hashes, because the addresses of test networks have another prefix.
            if (!Arrays.equals(KeyTools.addrToHash160(fid), KeyTools.addrToHash160(signer))) return false;
        }
        return true;
    }

    public UTXO[] listUnspent(){
        ListUnspentParams listUnspentParams = new ListUnspentParams(null, (String[]) null);
        RpcRequest jsonRPC2Request = new RpcRequest(LISTUNSPENT, listUnspentParams.toParams());
        Object result = RpcRequest.requestRpc(url, username, password, "listUnspent", jsonRPC2Request);
        return ObjectUtils.objectToClass(result, UTXO[].class);
    }

    public UTXO[] listUnspent(@Nullable String addr, @Nullable String minConf){
        ListUnspentParams listUnspentParams = new ListUnspentParams(minConf, new String[]{addr});
        RpcRequest jsonRPC2Request = new RpcRequest(LISTUNSPENT, listUnspentParams.toParams());
        Object result = RpcRequest.requestRpc(url, username, password, LISTUNSPENT, jsonRPC2Request);
        return ObjectUtils.objectToClass(result, UTXO[].class);
    }

    public UTXO[] listUnspent(@Nullable String addr, @Nullable String minConf, boolean includeUnsafe){
        ListUnspentParams listUnspentParams = new ListUnspentParams(minConf, new String[]{addr}, includeUnsafe);
        RpcRequest jsonRPC2Request = new RpcRequest(LISTUNSPENT, listUnspentParams.toParams());
        Object result = RpcRequest.requestRpc(url, username, password, LISTUNSPENT, jsonRPC2Request);
        return ObjectUtils.objectToClass(result, UTXO[].class);
    }
    private static class ListUnspentParams {
        private String minconf;
        private String maxconf;
        private String[] addresses;
        private boolean includeUnsafe = true;
        private String minimumAmount;
        private String maximumAmount;
        private String maximumCount;
        private String minimumSumAmount;
        private Map<String, Object> optionMap;

        public ListUnspentParams(String... addresses) {
            this.addresses = addresses;
        }

        public ListUnspentParams(String minconf, String... addresses) {
            this.minconf = minconf;
            this.addresses = addresses;
        }

        public ListUnspentParams(String minconf, String[] addresses, boolean includeUnsafe) {
            this.minconf = minconf;
            this.addresses = addresses;
            this.includeUnsafe = includeUnsafe;
        }

        public ListUnspentParams(String minconf, String maxconf, String[] addresses, boolean includeUnsafe, String minimumAmount, String maximumAmount, String maximumCount, String minimumSumAmount) {
            this.minconf = minconf;
            this.maxconf = maxconf;
            this.addresses = addresses;
            this.includeUnsafe = includeUnsafe;
            this.minimumAmount = minimumAmount;
            this.maximumAmount = maximumAmount;
            this.maximumCount = maximumCount;
            this.minimumSumAmount = minimumSumAmount;
        }

        public Object[] toParams() {
            List<Object> objects = new ArrayList<>();
            if (minconf != null) {
                objects.add(Long.parseLong(minconf));

                if (maxconf != null) objects.add(Long.parseLong(maxconf));
                else objects.add(999999999);

                if (addresses != null && addresses.length > 0) objects.add(addresses);
                else objects.add(new String[0]);

                objects.add(includeUnsafe);

                optionMap = new HashMap<>();
                if (minimumAmount != null)
                    optionMap.put("minimumAmount", NumberUtils.roundDouble8(Double.valueOf(minimumAmount)));
                if (maximumAmount != null)
                    optionMap.put("maximumAmount", NumberUtils.roundDouble8(Double.valueOf(maximumAmount)));
                if (maximumCount != null) optionMap.put("maximumCount", Long.parseLong(maximumCount));
                if (minimumSumAmount != null)
                    optionMap.put("minimumSumAmount", NumberUtils.roundDouble8(Double.valueOf(minimumSumAmount)));
            }
            if (optionMap != null && !optionMap.isEmpty()) objects.add(optionMap);

            return objects.toArray();

//            {"jsonrpc": "1.0", "id":"curltest", "method": "listunspent", "params": [6, 9999999, [] , true, { "minimumAmount": 5 }
        }

        public String toJson() {
            return new Gson().toJson(toParams());
        }

        public String getMinconf() {
            return minconf;
        }

        public void setMinconf(String minconf) {
            this.minconf = minconf;
        }

        public String getMaxconf() {
            return maxconf;
        }

        public void setMaxconf(String maxconf) {
            this.maxconf = maxconf;
        }

        public String[] getAddresses() {
            return addresses;
        }

        public void setAddresses(String[] addresses) {
            this.addresses = addresses;
        }

        public boolean isIncludeUnsafe() {
            return includeUnsafe;
        }

        public void setIncludeUnsafe(boolean includeUnsafe) {
            this.includeUnsafe = includeUnsafe;
        }

        public String getMinimumAmount() {
            return minimumAmount;
        }

        public void setMinimumAmount(String minimumAmount) {
            this.minimumAmount = minimumAmount;
        }

        public String getMaximumAmount() {
            return maximumAmount;
        }

        public void setMaximumAmount(String maximumAmount) {
            this.maximumAmount = maximumAmount;
        }

        public String getMaximumCount() {
            return maximumCount;
        }

        public void setMaximumCount(String maximumCount) {
            this.maximumCount = maximumCount;
        }

        public String getMinimumSumAmount() {
            return minimumSumAmount;
        }

        public void setMinimumSumAmount(String minimumSumAmount) {
            this.minimumSumAmount = minimumSumAmount;
        }

        public Map<String, Object> getOptionMap() {
            return optionMap;
        }

        public void setOptionMap(Map<String, Object> optionMap) {
            this.optionMap = optionMap;
        }
    }
    public String broadcast(String signedTx){
        return sendRawTransaction(signedTx);
    }
    public String sendRawTransaction(String signedTx){
        if(isBase64(signedTx))
            signedTx = StringUtils.base64ToHex(signedTx);
        String[] params = new String[]{signedTx};
        RpcRequest jsonRPC2Request = new RpcRequest(SENDRAWTRANSACTION, params);
        Object result = RpcRequest.requestRpc(url, username, password, SENDRAWTRANSACTION, jsonRPC2Request);
        if(Hex.isHexString((String) result) )return (String) result;
        else return JsonUtils.toNiceJson(result);
    }

    public Object decodeRawTransaction(String hex){
        String[] params = new String[]{hex};
        RpcRequest jsonRPC2Request = new RpcRequest(DECODERAWTRANSACTION, params);
        return RpcRequest.requestRpc(url, username, password, DECODERAWTRANSACTION, jsonRPC2Request);
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public String getBestBlockId() {
        return bestBlockId;
    }

    public void setBestBlockId(String bestBlockId) {
        this.bestBlockId = bestBlockId;
    }

    public long getBestHeight() {
        return bestHeight;
    }

    public void setBestHeight(long bestHeight) {
        this.bestHeight = bestHeight;
    }

    public PeerInfo[] getPeerInfo() {
        RpcRequest jsonRPC2Request = new RpcRequest(NasaRpcNames.GETPEERINFO, null);
        Object result = RpcRequest.requestRpc(url, username, password, NasaRpcNames.GETPEERINFO, jsonRPC2Request);
        return ObjectUtils.objectToClass(result, PeerInfo[].class);
    }

    public static class PeerInfo {
        private int id;
        private String addr;
        private String addrlocal;
        private String services;
        private boolean relaytxes;
        private long lastsend;
        private long lastrecv;
        private long bytessent;
        private long bytesrecv;
        private long conntime;
        private int timeoffset;
        private double pingtime;
        private double minping;
        private int version;
        private String subver;
        private boolean inbound;
        private long startingheight;
        private int synced_headers;
        private int synced_blocks;
        private boolean whitelisted;
        private double minfeefilter;

        public int getId() { return id; }
        public void setId(int id) { this.id = id; }
        public String getAddr() { return addr; }
        public void setAddr(String addr) { this.addr = addr; }
        public String getAddrlocal() { return addrlocal; }
        public void setAddrlocal(String addrlocal) { this.addrlocal = addrlocal; }
        public String getServices() { return services; }
        public void setServices(String services) { this.services = services; }
        public boolean isRelaytxes() { return relaytxes; }
        public void setRelaytxes(boolean relaytxes) { this.relaytxes = relaytxes; }
        public long getLastsend() { return lastsend; }
        public void setLastsend(long lastsend) { this.lastsend = lastsend; }
        public long getLastrecv() { return lastrecv; }
        public void setLastrecv(long lastrecv) { this.lastrecv = lastrecv; }
        public long getBytessent() { return bytessent; }
        public void setBytessent(long bytessent) { this.bytessent = bytessent; }
        public long getBytesrecv() { return bytesrecv; }
        public void setBytesrecv(long bytesrecv) { this.bytesrecv = bytesrecv; }
        public long getConntime() { return conntime; }
        public void setConntime(long conntime) { this.conntime = conntime; }
        public int getTimeoffset() { return timeoffset; }
        public void setTimeoffset(int timeoffset) { this.timeoffset = timeoffset; }
        public double getPingtime() { return pingtime; }
        public void setPingtime(double pingtime) { this.pingtime = pingtime; }
        public double getMinping() { return minping; }
        public void setMinping(double minping) { this.minping = minping; }
        public int getVersion() { return version; }
        public void setVersion(int version) { this.version = version; }
        public String getSubver() { return subver; }
        public void setSubver(String subver) { this.subver = subver; }
        public boolean isInbound() { return inbound; }
        public void setInbound(boolean inbound) { this.inbound = inbound; }
        public long getStartingheight() { return startingheight; }
        public void setStartingheight(long startingheight) { this.startingheight = startingheight; }
        public int getSynced_headers() { return synced_headers; }
        public void setSynced_headers(int synced_headers) { this.synced_headers = synced_headers; }
        public int getSynced_blocks() { return synced_blocks; }
        public void setSynced_blocks(int synced_blocks) { this.synced_blocks = synced_blocks; }
        public boolean isWhitelisted() { return whitelisted; }
        public void setWhitelisted(boolean whitelisted) { this.whitelisted = whitelisted; }
        public double getMinfeefilter() { return minfeefilter; }
        public void setMinfeefilter(double minfeefilter) { this.minfeefilter = minfeefilter; }
    }

    public NetworkInfo getNetworkInfo() {
        RpcRequest jsonRPC2Request = new RpcRequest(NasaRpcNames.GETNETWORKINFO, null);
        Object result = RpcRequest.requestRpc(url, username, password, NasaRpcNames.GETNETWORKINFO, jsonRPC2Request);
        return ObjectUtils.objectToClass(result, NetworkInfo.class);
    }

    public static class NetworkInfo {
        private int version;
        private String subversion;
        private int protocolversion;
        private String localservices;
        private boolean localrelay;
        private int timeoffset;
        private boolean networkactive;
        private int connections;
        private List<Network> networks;
        private double relayfee;
        private double incrementalfee;
        private String warnings;

        public int getVersion() { return version; }
        public void setVersion(int version) { this.version = version; }
        public String getSubversion() { return subversion; }
        public void setSubversion(String subversion) { this.subversion = subversion; }
        public int getProtocolversion() { return protocolversion; }
        public void setProtocolversion(int protocolversion) { this.protocolversion = protocolversion; }
        public String getLocalservices() { return localservices; }
        public void setLocalservices(String localservices) { this.localservices = localservices; }
        public boolean isLocalrelay() { return localrelay; }
        public void setLocalrelay(boolean localrelay) { this.localrelay = localrelay; }
        public int getTimeoffset() { return timeoffset; }
        public void setTimeoffset(int timeoffset) { this.timeoffset = timeoffset; }
        public boolean isNetworkactive() { return networkactive; }
        public void setNetworkactive(boolean networkactive) { this.networkactive = networkactive; }
        public int getConnections() { return connections; }
        public void setConnections(int connections) { this.connections = connections; }
        public List<Network> getNetworks() { return networks; }
        public void setNetworks(List<Network> networks) { this.networks = networks; }
        public double getRelayfee() { return relayfee; }
        public void setRelayfee(double relayfee) { this.relayfee = relayfee; }
        public double getIncrementalfee() { return incrementalfee; }
        public void setIncrementalfee(double incrementalfee) { this.incrementalfee = incrementalfee; }
        public String getWarnings() { return warnings; }
        public void setWarnings(String warnings) { this.warnings = warnings; }
    }

    public static class Network {
        private String name;
        private boolean limited;
        private boolean reachable;
        private String proxy;
        private boolean proxy_randomize_credentials;

        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public boolean isLimited() { return limited; }
        public void setLimited(boolean limited) { this.limited = limited; }
        public boolean isReachable() { return reachable; }
        public void setReachable(boolean reachable) { this.reachable = reachable; }
        public String getProxy() { return proxy; }
        public void setProxy(String proxy) { this.proxy = proxy; }
        public boolean isProxy_randomize_credentials() { return proxy_randomize_credentials; }
        public void setProxy_randomize_credentials(boolean proxy_randomize_credentials) { this.proxy_randomize_credentials = proxy_randomize_credentials; }
    }
}
