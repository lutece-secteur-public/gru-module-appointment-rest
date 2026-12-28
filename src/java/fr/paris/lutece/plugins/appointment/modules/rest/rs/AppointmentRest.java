/*
 * Copyright (c) 2002-2023, City of Paris
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions
 * are met:
 *
 *  1. Redistributions of source code must retain the above copyright notice
 *     and the following disclaimer.
 *
 *  2. Redistributions in binary form must reproduce the above copyright notice
 *     and the following disclaimer in the documentation and/or other materials
 *     provided with the distribution.
 *
 *  3. Neither the name of 'Mairie de Paris' nor 'Lutece' nor the names of its
 *     contributors may be used to endorse or promote products derived from
 *     this software without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDERS OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 *
 * License 1.0
 */
package fr.paris.lutece.plugins.appointment.modules.rest.rs;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import fr.paris.lutece.plugins.appointment.modules.rest.pojo.AppointmentSlotsSearchPOJO;
import fr.paris.lutece.plugins.appointment.modules.rest.rs.filter.QueryParamValidator;
import fr.paris.lutece.plugins.appointment.modules.rest.rs.filter.ValidationErrorResponse;
import fr.paris.lutece.plugins.appointment.modules.rest.service.IAppointmentRestService;
import fr.paris.lutece.plugins.appointment.modules.rest.util.contsants.AppointmentRestConstants;
import fr.paris.lutece.plugins.appointment.service.AppointmentPlugin;
import fr.paris.lutece.plugins.rest.service.RestConstants;
import fr.paris.lutece.portal.service.util.RepeatedErrorLog;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import fr.paris.lutece.portal.service.util.AppPropertiesService;
import fr.paris.lutece.util.httpaccess.HttpAccessException;
import fr.paris.lutece.util.httpaccess.InvalidResponseStatus;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import jakarta.enterprise.context.ApplicationScoped;

import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Set;
import java.util.List;
import java.util.Optional;

@ApplicationScoped
@Path( RestConstants.BASE_PATH + AppointmentPlugin.PLUGIN_NAME )
public class AppointmentRest
{
    private static final Logger LOGGER = LogManager.getLogger( );
    private static final RepeatedErrorLog SEARCH_ERRORS = new RepeatedErrorLog( LOGGER );
    private static final String KEY_REFUSED = "refused ";
    private static final Set<String> SEARCH_ERROR_KEYS = ConcurrentHashMap.newKeySet( );

    public static final String SOLR_EXCEPTION = "appointment-rest.solr.exception.message";
    public static final String JSON_EXCEPTION = "appointment-rest.json.exception.message";
    private static final String PROPERTY_HUB_AUTH_TOKEN = "appointment-rest.hub.auth.token";
    private static final String HEADER_HUB_AUTH_TOKEN = "X-Hub-Rdv-Auth-Token";
    private static final int DEFAULT_DOCUMENTS_NUMBER = 1;
    private static final int STATUS_UNPROCESSABLE_ENTITY = 422;
    private static final String JSON_TAG_DETAIL = "detail";
    private static final ObjectMapper MAPPER = new ObjectMapper( ).registerModule( new JavaTimeModule( ) );

    @Inject
    IAppointmentRestService _appointmentRestService;

    /**
     * Get the free slots of the requested meeting points between two dates.
     *
     * @param request
     *            the request
     * @param appointementIds
     *            the meeting point ids
     * @param startDate
     *            the first day, yyyy-MM-dd
     * @param endDate
     *            the last day, yyyy-MM-dd
     * @param reason
     *            the reason of the appointment
     * @param documentsNumber
     *            the number of documents, one by default
     * @return the slots of each meeting point, 401 without the hub token, 422 on invalid parameters, 503 when the search
     *         engine cannot be reached
     */
    @GET
    @Path( AppointmentRestConstants.SLASH + AppointmentRestConstants.PATH_API + AppointmentRestConstants.SLASH + AppointmentRestConstants.PATH_AVAILABLE_SLOTS )
    @Produces( MediaType.APPLICATION_JSON )
    public Response getAvailableTimeSlots( @Context HttpServletRequest request,
            @QueryParam( value = AppointmentRestConstants.JSON_TAG_MEETING_POINT_IDS ) List<String> appointementIds,
            @QueryParam( value = AppointmentRestConstants.JSON_TAG_START_DATE ) String startDate,
            @QueryParam( value = AppointmentRestConstants.JSON_TAG_END_DATE ) String endDate,
            @QueryParam( value = AppointmentRestConstants.JSON_TAG_REASON ) String reason,
            @QueryParam( value = AppointmentRestConstants.JSON_TAG_DOCUMENTS_NUMBER ) String documentsNumber )
    {
        if ( !isHubAuthorized( request ) )
        {
            return Response.status( Response.Status.UNAUTHORIZED ).build( );
        }
        try
        {
            ValidationErrorResponse errors = QueryParamValidator.validate( request );
            if ( CollectionUtils.isNotEmpty( errors.getDetail( ) ) )
            {
                return json( STATUS_UNPROCESSABLE_ENTITY, errors );
            }
            AppointmentSlotsSearchPOJO search = new AppointmentSlotsSearchPOJO( appointementIds,
                    LocalDate.parse( startDate, AppointmentRestConstants.SEARCH_DATE_FORMATTER ),
                    LocalDate.parse( endDate, AppointmentRestConstants.SEARCH_DATE_FORMATTER ), reason,
                    Optional.ofNullable( documentsNumber ).map( Integer::valueOf ).orElse( DEFAULT_DOCUMENTS_NUMBER ) );
            Object slots = _appointmentRestService.getAvailableTimeSlots( search );
            endSearchEngineErrors( );
            return json( Response.Status.OK.getStatusCode( ), slots );
        }
        catch( HttpAccessException e )
        {
            logSearchEngineError( e );
            return error( Response.Status.SERVICE_UNAVAILABLE, AppPropertiesService.getProperty( SOLR_EXCEPTION ) );
        }
        catch( JsonProcessingException e )
        {
            logSearchEngineError( e );
            return error( Response.Status.BAD_GATEWAY, AppPropertiesService.getProperty( JSON_EXCEPTION ) );
        }
    }

    /**
     * Get the meeting points managed by the site, one per appointment form indexed in the search engine.
     *
     * @param request
     *            the request
     * @return the meeting points, 401 without the hub token, 503 when the search engine cannot be reached
     */
    @GET
    @Path( AppointmentRestConstants.SLASH + AppointmentRestConstants.PATH_API + AppointmentRestConstants.SLASH
            + AppointmentRestConstants.PATH_MANAGED_MEETING_POINTS )
    @Produces( MediaType.APPLICATION_JSON )
    public Response getManagedMeetingPoints( @Context HttpServletRequest request )
    {
        if ( !isHubAuthorized( request ) )
        {
            return Response.status( Response.Status.UNAUTHORIZED ).build( );
        }
        try
        {
            Object meetingPoints = _appointmentRestService.getManagedMeetingPoints( );
            endSearchEngineErrors( );
            return json( Response.Status.OK.getStatusCode( ), meetingPoints );
        }
        catch( HttpAccessException e )
        {
            logSearchEngineError( e );
            return error( Response.Status.SERVICE_UNAVAILABLE, AppPropertiesService.getProperty( SOLR_EXCEPTION ) );
        }
        catch( JsonProcessingException e )
        {
            logSearchEngineError( e );
            return error( Response.Status.BAD_GATEWAY, AppPropertiesService.getProperty( JSON_EXCEPTION ) );
        }
    }

    /**
     * Logs a failure of the search engine once, then counts it: a visitor can cause it, and its message may hold the query and the answer of the search
     * engine
     *
     * @param e
     *            the failure
     */
    private static void logSearchEngineError( Exception e )
    {
        String strReason = e instanceof InvalidResponseStatus ? "status " + ( (InvalidResponseStatus) e ).getResponseStatus( ) : RepeatedErrorLog.describe( e );
        if ( isRequestRefused( e ) )
        {
            SEARCH_ERRORS.warnWithoutException( KEY_REFUSED + strReason, "Appointment REST: the search engine refused a request (" + strReason + ")", e );
            return;
        }
        SEARCH_ERROR_KEYS.add( strReason );
        SEARCH_ERRORS.errorWithoutException( strReason, "Appointment REST: no valid answer of the search engine (" + strReason + ")", e );
    }

    /**
     * Tells a refusal of one request (4xx) from a failure of the service: no answer, 5xx, access refused, wrong address or too many calls
     *
     * @param e
     *            the failure
     * @return true if only this request is refused
     */
    private static boolean isRequestRefused( Exception e )
    {
        if ( !( e instanceof InvalidResponseStatus ) )
        {
            return false;
        }
        int nStatus = ( (InvalidResponseStatus) e ).getResponseStatus( );
        return nStatus >= 400 && nStatus < 500 && nStatus != 401 && nStatus != 403 && nStatus != 404 && nStatus != 405 && nStatus != 429;
    }

    /**
     * Ends the failures of the search engine: it answers
     */
    private static void endSearchEngineErrors( )
    {
        long lCount = 0;

        for ( String strKey : SEARCH_ERROR_KEYS )
        {
            SEARCH_ERROR_KEYS.remove( strKey );
            lCount += SEARCH_ERRORS.end( strKey );
        }

        if ( lCount > 0 )
        {
            LOGGER.info( "Appointment REST: the search engine answers again after {} failure(s) on this instance", lCount );
        }
    }

    /**
     * Write an answer with Jackson, the serializer the Jackson annotations of the api objects are written for: the
     * container's own JSON binding ignores them and would change the field names the hub reads.
     *
     * @param nStatus
     *            the HTTP status
     * @param entity
     *            the object to write
     * @return the JSON answer
     * @throws JsonProcessingException
     *             if the object cannot be written
     */
    private static Response json( int nStatus, Object entity ) throws JsonProcessingException
    {
        return Response.status( nStatus ).type( MediaType.APPLICATION_JSON_TYPE ).entity( MAPPER.writeValueAsString( entity ) ).build( );
    }

    /**
     * Write an error answer as JSON, {"detail": "message"}, so that the body matches the announced content type.
     *
     * @param status
     *            the HTTP status
     * @param strMessage
     *            the error message
     * @return the JSON error answer
     */
    private static Response error( Response.Status status, String strMessage )
    {
        return Response.status( status ).type( MediaType.APPLICATION_JSON_TYPE )
                .entity( MAPPER.createObjectNode( ).put( JSON_TAG_DETAIL, strMessage ).toString( ) ).build( );
    }

    /**
     * Check the token of the ANTS hub: when the site configures one (appointment-rest.hub.auth.token), every call must
     * carry it in the X-Hub-Rdv-Auth-Token header; without a configured token the API stays open as before.
     *
     * @param request
     *            the request
     * @return true when the call may be served
     */
    private static boolean isHubAuthorized( HttpServletRequest request )
    {
        String strToken = AppPropertiesService.getProperty( PROPERTY_HUB_AUTH_TOKEN );
        if ( StringUtils.isBlank( strToken ) )
        {
            return true;
        }
        String strReceived = request.getHeader( HEADER_HUB_AUTH_TOKEN );
        return strReceived != null && MessageDigest.isEqual( strToken.getBytes( StandardCharsets.UTF_8 ), strReceived.getBytes( StandardCharsets.UTF_8 ) );
    }
}
