package api;

import data.apipData.Sort;
import data.fcData.DiskItem;
import server.DiskApiNames;
import data.fcData.ReplyBody;
import initial.Initiator;
import utils.http.AuthType;
import server.FcHttpRequestHandler;
import server.HttpRequestChecker;
import config.Settings;

import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.ArrayList;

import static constants.FieldNames.DID;
import static constants.FieldNames.SINCE;
import static constants.Strings.DATA;

@WebServlet(name = DiskApiNames.LIST, value ="/"+ DiskApiNames.LIST+"/"+ DiskApiNames.VER_1)
public class List extends HttpServlet {

    private final Settings settings = Initiator.settings;

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        AuthType authType = AuthType.FC_SIGN_URL;
        doRequest(request, response, authType);
    }

    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response) {
        AuthType authType = AuthType.ENCRYPTED;
        doRequest(request, response, authType);
    }

    private void doRequest(HttpServletRequest request, HttpServletResponse response, AuthType authType) {
        ReplyBody replier = new ReplyBody(settings);

        //Check authorization
        HttpRequestChecker httpRequestChecker = new HttpRequestChecker(settings, replier);
        if (!httpRequestChecker.checkRequestHttp(request, response, authType)) return;

        //Do request
        FcHttpRequestHandler fcHttpRequestHandler = new FcHttpRequestHandler(replier, settings);
        ArrayList<Sort> defaultSortList=null;

        if(httpRequestChecker.getRequestBody()==null || httpRequestChecker.getRequestBody().getFcdsl()==null|| httpRequestChecker.getRequestBody().getFcdsl().getSort()==null)
            defaultSortList = Sort.makeSortList(SINCE, true, DID, true, null, null);


        java.util.List<DiskItem> meetList = fcHttpRequestHandler.doRequest(Settings.addSidBriefToName(settings.getSid(), DATA), defaultSortList, DiskItem.class);

        if(meetList==null){
            replier.replyHttp(fcHttpRequestHandler.getFinalReplyJson(),response);
        }

        replier.reply0SuccessHttp(meetList,response);
    }
}
