package data.feipData;


import java.util.List;
import java.util.Map;

import constants.FieldNames;

import java.util.HashMap;

public class TokenOpData {

    private String tokenId;
    private List<String> tokenIds;
    private String op;
    private String name;
    private String desc;
    private String consensusId;
    private String capacity;
    private String decimal;
    private Boolean transferable;
    private Boolean closable;
    private Boolean openIssue;
    private String maxAmtPerIssue;
    private String minCddPerIssue;
    private String maxIssuesPerAddr;
    /** Record id of the FEIP24 Image shown as this token's logo. */
    private String logo;
    /** The name {@code logo} had until 2026-12-04. Read on old deploys only; never write it. */
    @Deprecated
    private String cover;
    private List<TokenHistory.FidAmount> issueTo;
    private List<TokenHistory.FidAmount> transferTo;

    public enum Op {
        DEPLOY(FeipOp.DEPLOY),
        ISSUE(FeipOp.ISSUE),
        TRANSFER(FeipOp.TRANSFER),
        DESTROY(FeipOp.DESTROY),
        CLOSE(FeipOp.CLOSE);

        private final FeipOp feipOp;

        Op(FeipOp feipOp) {
            this.feipOp = feipOp;
        }

        public FeipOp getFeipOp() {
            return feipOp;
        }

        public static Op fromValue(String value) {
            for (Op op : Op.values()) {
                if (op.getFeipOp().getValue().equals(value)) {
                    return op;
                }
            }
            return null;
        }
        public String toLowerCase() {
            return feipOp.getValue().toLowerCase();
        }
    }

    public static final Map<String, String[]> OP_FIELDS = new HashMap<>();
    static {
        OP_FIELDS.put(Op.DEPLOY.toLowerCase(), new String[]{FieldNames.NAME, FieldNames.DESC, FieldNames.CONSENSUS_ID, FieldNames.CAPACITY,
                FieldNames.DECIMAL, FieldNames.TRANSFERABLE, FieldNames.CLOSABLE, FieldNames.OPEN_ISSUE, FieldNames.MAX_AMT_PER_ISSUE, FieldNames.MIN_CDD_PER_ISSUE, FieldNames.MAX_ISSUES_PER_ADDR, FieldNames.LOGO});
        OP_FIELDS.put(Op.ISSUE.toLowerCase(), new String[]{FieldNames.TOKEN_ID, FieldNames.ISSUE_TO});
        OP_FIELDS.put(Op.TRANSFER.toLowerCase(), new String[]{FieldNames.TOKEN_ID, FieldNames.TRANSFER_TO});
        OP_FIELDS.put(Op.DESTROY.toLowerCase(), new String[]{FieldNames.TOKEN_IDS});
        OP_FIELDS.put(Op.CLOSE.toLowerCase(), new String[]{FieldNames.TOKEN_IDS});
    }

    /**
     * Makes the data of the deploy operation. The tokenId of the new token is
     * the id of the deploy TX, so it is never included in the deploy data.
     */
    public static TokenOpData makeDeploy(String name, String desc, String consensusId,
                                         String capacity, String decimal, Boolean transferable, Boolean closable, Boolean openIssue,
                                         String maxAmtPerIssue, String minCddPerIssue, String maxIssuesPerAddr) {
        return makeDeploy(name, desc, consensusId, capacity, decimal, transferable, closable, openIssue,
                maxAmtPerIssue, minCddPerIssue, maxIssuesPerAddr, null);
    }

    /** As above, with {@code logo}: the record id of a FEIP24 Image published by the deployer, or null. */
    public static TokenOpData makeDeploy(String name, String desc, String consensusId,
                                         String capacity, String decimal, Boolean transferable, Boolean closable, Boolean openIssue,
                                         String maxAmtPerIssue, String minCddPerIssue, String maxIssuesPerAddr, String logo) {
        TokenOpData data = new TokenOpData();
        data.setOp(Op.DEPLOY.toLowerCase());
        data.setName(name);
        data.setDesc(desc);
        data.setConsensusId(consensusId);
        data.setCapacity(capacity);
        data.setDecimal(decimal);
        data.setTransferable(transferable);
        data.setClosable(closable);
        data.setOpenIssue(openIssue);
        data.setMaxAmtPerIssue(maxAmtPerIssue);
        data.setMinCddPerIssue(minCddPerIssue);
        data.setMaxIssuesPerAddr(maxIssuesPerAddr);
        data.setLogo(logo);
        return data;
    }

    public static TokenOpData makeIssue(String tokenId, List<TokenHistory.FidAmount> issueTo) {
        TokenOpData data = new TokenOpData();
        data.setOp(Op.ISSUE.toLowerCase());
        data.setTokenId(tokenId);
        data.setIssueTo(issueTo);
        return data;
    }

    public static TokenOpData makeTransfer(String tokenId, List<TokenHistory.FidAmount> transferTo) {
        TokenOpData data = new TokenOpData();
        data.setOp(Op.TRANSFER.toLowerCase());
        data.setTokenId(tokenId);
        data.setTransferTo(transferTo);
        return data;
    }

    /**
     * Makes the data of the destroy operation which burns the whole balance
     * of the signer. The tokenIds list has to contain exactly one tokenId.
     */
    public static TokenOpData makeDestroy(String tokenId) {
        TokenOpData data = new TokenOpData();
        data.setOp(Op.DESTROY.toLowerCase());
        data.setTokenIds(List.of(tokenId));
        return data;
    }

    public static TokenOpData makeClose(List<String> tokenIds) {
        TokenOpData data = new TokenOpData();
        data.setOp(Op.CLOSE.toLowerCase());
        data.setTokenIds(tokenIds);
        return data;
    }
    public String getTokenId() {
        return tokenId;
    }

    public List<String> getTokenIds() {
        return tokenIds;
    }
    public void setTokenIds(List<String> tokenIds) {
        this.tokenIds = tokenIds;
    }

    public void setTokenId(String tokenId) {
        this.tokenId = tokenId;
    }

    public String getOp() {
        return op;
    }

    public void setOp(String op) {
        this.op = op;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getDesc() {
        return desc;
    }

    public void setDesc(String desc) {
        this.desc = desc;
    }

    public String getConsensusId() {
        return consensusId;
    }

    public void setConsensusId(String consensusId) {
        this.consensusId = consensusId;
    }

    public String getCapacity() {
        return capacity;
    }

    public void setCapacity(String capacity) {
        this.capacity = capacity;
    }

    public String getDecimal() {
        return decimal;
    }

    public void setDecimal(String decimal) {
        this.decimal = decimal;
    }

    public Boolean getTransferable() {
        return transferable;
    }

    public void setTransferable(Boolean transferable) {
        this.transferable = transferable;
    }

    public Boolean getClosable() {
        return closable;
    }

    public void setClosable(Boolean closable) {
        this.closable = closable;
    }

    public Boolean getOpenIssue() {
        return openIssue;
    }

    public void setOpenIssue(Boolean openIssue) {
        this.openIssue = openIssue;
    }

    public String getMaxAmtPerIssue() {
        return maxAmtPerIssue;
    }

    public void setMaxAmtPerIssue(String maxAmtPerIssue) {
        this.maxAmtPerIssue = maxAmtPerIssue;
    }

    public String getMinCddPerIssue() {
        return minCddPerIssue;
    }

    public void setMinCddPerIssue(String minCddPerIssue) {
        this.minCddPerIssue = minCddPerIssue;
    }

    public String getMaxIssuesPerAddr() {
        return maxIssuesPerAddr;
    }

    public void setMaxIssuesPerAddr(String maxIssuesPerAddr) {
        this.maxIssuesPerAddr = maxIssuesPerAddr;
    }

    public List<TokenHistory.FidAmount> getIssueTo() {
        return issueTo;
    }

    public void setIssueTo(List<TokenHistory.FidAmount> issueTo) {
        this.issueTo = issueTo;
    }

    public List<TokenHistory.FidAmount> getTransferTo() {
        return transferTo;
    }

    public void setTransferTo(List<TokenHistory.FidAmount> transferTo) {
        this.transferTo = transferTo;
    }

    public String getLogo() {
        return logo;
    }

    public void setLogo(String logo) {
        this.logo = logo;
    }

    @Deprecated
    public String getCover() {
        return cover;
    }

    @Deprecated
    public void setCover(String cover) {
        this.cover = cover;
    }
}
