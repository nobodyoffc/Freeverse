package Disk;

import config.Settings;
import core.crypto.EncryptedUpload;
import constants.ApipApiNames;
import constants.CodeMessage;
import data.fcData.DiskItem;
import data.fcData.ReplyBody;
import fapi.components.disk.FapiDiskHandler;
import initial.Initiator;
import server.HttpRequestChecker;
import utils.http.AuthType;

import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;

/**
 * DISK PUT: store a file with an expiration (dataLifeDays), returning its DiskItem.
 *
 * <p>Takes either a plain file body (open unless the server sets {@code forbidFreeApi}) or an
 * upload encrypted to the dealer ({@link EncryptedUpload}, Content-Type
 * {@value EncryptedUpload#CONTENT_TYPE}), which identifies and charges the uploader. Both are
 * streamed to disk. Storage is handled by {@link FapiDiskHandler} via
 * {@link DiskStore} (no {@code DiskManager}).
 */
@WebServlet(name = ApipApiNames.DISK_PUT + "_DISK",
        value = "/" + ApipApiNames.DISK_SN + "/" + ApipApiNames.DISK_PUT + "/" + ApipApiNames.VER_1)
public class Put extends HttpServlet {
    private final Settings settings = Initiator.settings;

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) {
        new ReplyBody(settings).replyHttp(CodeMessage.Code1017MethodNotAvailable, response);
    }

    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
        store(request, response, false);
    }

    static void store(HttpServletRequest request, HttpServletResponse response, boolean permanent) throws IOException {
        Settings settings = Initiator.settings;
        ReplyBody replier = new ReplyBody(settings);

        HttpRequestChecker httpRequestChecker = new HttpRequestChecker(settings, replier);
        InputStream data;
        String contentType = request.getContentType();
        if (contentType != null && contentType.startsWith(EncryptedUpload.CONTENT_TYPE)) {
            // Encrypted to the dealer: the uploader is known and charged, and the reply is encrypted.
            EncryptedUpload.Opened opened = httpRequestChecker.checkEncryptedUpload(request, response);
            if (opened == null) return;
            data = opened.data;
        } else {
            // A plain file body: open unless the server sets forbidFreeApi.
            if (!httpRequestChecker.checkRequestHttp(request, response, AuthType.FC_SIGN_URL))
                return;
            data = request.getInputStream();
        }

        FapiDiskHandler diskHandler = DiskStore.handler();
        long dataLifeDays = DiskStore.defaultDataLifeDays();

        DiskItem diskItem;
        try (InputStream inputStream = data) {
            // An encrypted upload's stream throws at its end if the body was changed, and
            // storeFromStream then discards the file it was writing.
            diskItem = diskHandler.storeFromStream(inputStream, -1, permanent, dataLifeDays);
        } catch (EncryptedUpload.BadUploadException e) {
            replier.replyHttp(CodeMessage.Code1029FailedToDecrypt, e.getMessage(), response);
            return;
        } catch (IllegalArgumentException e) {
            replier.replyOtherErrorHttp("File content is required.", response);
            return;
        } catch (Exception e) {
            replier.replyOtherErrorHttp("Failed to store the data: " + e.getMessage(), response);
            return;
        }

        replier.reply0SuccessHttp(diskItem, response);
    }
}
