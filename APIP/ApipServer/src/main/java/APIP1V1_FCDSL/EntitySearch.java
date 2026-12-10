package APIP1V1_FCDSL;

import constants.ApipApiNames;
import data.apipData.Sort;
import data.fcData.FcEntity;
import data.fcData.ReplyBody;
import initial.Initiator;
import utils.EsUtils;
import utils.http.AuthType;
import server.FcHttpRequestHandler;
import server.HttpRequestChecker;

import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.ArrayList;

import static constants.FieldNames.ID;

@WebServlet(name = ApipApiNames.ENTITY_SEARCH, value = "/"+ ApipApiNames.SN_1+"/"+ ApipApiNames.ENTITY_SEARCH +"/"+ ApipApiNames.VER_1)
public class EntitySearch extends HttpServlet {
    private final FcHttpRequestHandler fcHttpRequestHandler;
    private final ReplyBody replier;
    private final HttpRequestChecker httpRequestChecker;

    public EntitySearch() {
        config.Settings settings = Initiator.settings;
        this.replier = new ReplyBody(settings);
        this.httpRequestChecker = new HttpRequestChecker(settings, replier);
        this.fcHttpRequestHandler = new FcHttpRequestHandler(replier, settings);
    }

    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException, ServletException {
        AuthType authType = AuthType.ENCRYPTED;
        doRequest(request, response, authType);
    }

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException, ServletException {
        AuthType authType = AuthType.FC_SIGN_URL;
        doRequest(request, response, authType);
    }

    protected void doRequest(HttpServletRequest request, HttpServletResponse response, AuthType authType) {
        boolean isOk = httpRequestChecker.checkRequestHttp(request, response, authType);
        if (!isOk) {
            return;
        }

        // Get entity name from FCDSL
        String entityName = httpRequestChecker.getRequestBody().getFcdsl().getEntity();
        if (entityName == null || entityName.isEmpty()) {
            replier.replyOtherErrorHttp("The parameter 'entity' is required.", response);
            return;
        }

        // Convert entity name to ES index name
        String indexName = EsUtils.convertEntityNameToIndexName(entityName);

        // Get entity class - try converted name first, then try original lowercase
        Class<?> entityClass = FcEntity.getEntityClass(indexName);
        if (entityClass == null) {
            // Try with original name in lowercase
            String lowerEntityName = entityName.toLowerCase();
            if (!lowerEntityName.equals(indexName)) {
                entityClass = FcEntity.getEntityClass(lowerEntityName);
                if (entityClass != null) {
                    indexName = lowerEntityName;
                }
            }
        }
        
        if (entityClass == null) {
            replier.replyOtherErrorHttp("Unknown entity type: " + entityName, response);
            return;
        }

        // Set default sort (by ID)
        ArrayList<Sort> defaultSortList = Sort.makeSortList(ID, true, null, null, null, null);

        // Request
        fcHttpRequestHandler.doSearchRequest(indexName, entityClass, defaultSortList, request, response, authType);
    }

}

