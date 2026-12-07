package com.acme.modres;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import javax.naming.InitialContext;
import javax.servlet.ServletException;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import com.acme.modres.mbean.IOUtils;

import com.acme.modres.mbean.reservation.ReservationCheckerData;
import com.acme.modres.mbean.reservation.Reservation;

import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

@WebServlet({ "/resorts/availability" })
public class AvailabilityCheckerServlet extends HttpServlet {
  private static final long serialVersionUID = 1L;

  private static final Logger logger = Logger.getLogger(AvailabilityCheckerServlet.class.getName());

  private static InitialContext context;

  private ReservationCheckerData reservationCheckerData;

  @Override
  public void init() {
    // load reserved dates
    this.reservationCheckerData = new ReservationCheckerData(IOUtils.getReservationListFromConfig());
  }

  @Override
  protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException, ServletException {

    String methodName = "doGet";
    logger.entering(AvailabilityCheckerServlet.class.getName(), methodName);
    int statusCode = 200;

    String selectedDateStr = request.getParameter("date");
    boolean parsedDate = reservationCheckerData.setSelectedDate(selectedDateStr);
    if (!parsedDate || reservationCheckerData.getReservationList() == null) {
      statusCode = 500;
      reservationCheckerData.setAvailablility(false);
    } else {
      List<Reservation> reservations = reservationCheckerData.getReservationList().getReservations();
      boolean isAvailible = true;

      DateTimeFormatter formatter = DateTimeFormatter.ofPattern(Constants.DATA_FORMAT);
      for (Reservation reservation : reservations) {
        try {
          LocalDate fromDate = LocalDate.parse(reservation.getFromDate(), formatter);
          LocalDate toDate = LocalDate.parse(reservation.getToDate(), formatter);
          LocalDate selectedDate = reservationCheckerData.getSelectedDate();

          if (selectedDate.isAfter(fromDate) && selectedDate.isBefore(toDate)) {
            isAvailible = false;
            break;
          }
        } catch (DateTimeParseException ex) {
          ex.printStackTrace();
        }
      }

      reservationCheckerData.setAvailablility(isAvailible);

      // Adjust the status code based on availability
      if (!isAvailible) {
        statusCode = 201;
      }
    }

    // Send the response
    PrintWriter out = response.getWriter();
    response.setContentType("application/json");
    response.setCharacterEncoding("UTF-8");
    out.print("{\"availability\": \"" + String.valueOf(reservationCheckerData.isAvailible()) + "\"}");
    response.setStatus(statusCode);
  }

  /**
   * Returns the weather information for a given city
   */
  protected void doPost(HttpServletRequest request, HttpServletResponse response)
      throws ServletException, IOException {

    doGet(request, response);
  }

  /**
   * Exports reservations by reading reservations.json from Amazon S3,
   * creating a zip archive in memory, and uploading the result back to S3.
   * Replaces the previous hard-coded file path operations (FileInputStream on
   * a local file at line 112) with cloud-native Amazon S3 object storage.
   *
   * Environment variables required:
   *   S3_BUCKET_NAME  - the S3 bucket that holds reservations.json and receives reservations.zip
   */
  protected int exportRevervations(String selectedDateStr) {
    String s3BucketName = System.getenv("S3_BUCKET_NAME");
    String s3SourceKey = "reservations.json";
    String s3DestKey = "reservations.zip";

    // Use try-with-resources to ensure S3Client (AutoCloseable) is always closed,
    // preventing resource exhaustion in containerized AWS environments (cr-java-0098).
    try (S3Client s3Client = S3Client.builder().build()) {
      // Read reservations.json content from S3 (replaces FileInputStream on local file at line 112)
      GetObjectRequest getObjectRequest = GetObjectRequest.builder()
          .bucket(s3BucketName)
          .key(s3SourceKey)
          .build();

      byte[] fileContent;
      try (ResponseInputStream<GetObjectResponse> s3Object = s3Client.getObject(getObjectRequest)) {
        fileContent = readAllBytes(s3Object);
      }

      // Create zip archive in memory (replaces FileOutputStream to local zipPath)
      ByteArrayOutputStream baos = new ByteArrayOutputStream();
      try (ZipOutputStream zipOut = new ZipOutputStream(baos)) {
        ZipEntry zipEntry = new ZipEntry(s3SourceKey);
        zipOut.putNextEntry(zipEntry);
        zipOut.write(fileContent);
        zipOut.closeEntry();
      }

      byte[] zipBytes = baos.toByteArray();

      // Upload the zip archive to S3 (replaces writing to local file system)
      PutObjectRequest putObjectRequest = PutObjectRequest.builder()
          .bucket(s3BucketName)
          .key(s3DestKey)
          .contentType("application/zip")
          .build();

      s3Client.putObject(putObjectRequest, RequestBody.fromBytes(zipBytes));

      logger.info("Successfully exported reservations zip to S3: s3://" + s3BucketName + "/" + s3DestKey);
      return 0;

    } catch (S3Exception e) {
      logger.severe("S3 error during reservation export: " + e.awsErrorDetails().errorMessage());
      e.printStackTrace();
    } catch (IOException e) {
      logger.severe("IO error during reservation export: " + e.getMessage());
      e.printStackTrace();
    } catch (Throwable e) {
      logger.severe("Unexpected error during reservation export: " + e.getMessage());
      e.printStackTrace();
    }
    return -1;
  }

  /**
   * Reads all bytes from an InputStream.
   */
  private byte[] readAllBytes(InputStream inputStream) throws IOException {
    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    byte[] chunk = new byte[1024];
    int bytesRead;
    while ((bytesRead = inputStream.read(chunk)) != -1) {
      buffer.write(chunk, 0, bytesRead);
    }
    return buffer.toByteArray();
  }

}
