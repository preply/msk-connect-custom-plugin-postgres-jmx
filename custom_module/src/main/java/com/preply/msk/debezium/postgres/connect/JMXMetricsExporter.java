package com.preply.msk.debezium.postgres.connect;

import org.slf4j.*;

import com.preply.msk.debezium.postgres.connect.DebeziumPostgresMetricsConnector;

import software.amazon.awssdk.regions.*;
import software.amazon.awssdk.services.cloudwatch.*;
import software.amazon.awssdk.services.cloudwatch.model.*;

import javax.management.*;
import javax.management.remote.*;
import java.io.*;
import java.time.*;
import java.time.format.*;
import java.util.*;

import static com.preply.msk.debezium.postgres.connect.Configuration.*;


public class JMXMetricsExporter extends TimerTask{

	private static final Logger LOGGER = LoggerFactory.getLogger(JMXMetricsExporter.class);

	@Override
	public void run() {
		extractJMXMetrics();
	}

	private void pushCWMetric(MBeanServerConnection mbsc, ObjectName connectorMBean, String dimensionTypeValue, Set<String> metricsSet) {
		// TODO: get region from env variable
		Region region = Region.of(DebeziumPostgresMetricsConnector.getCWRegion());
		CloudWatchClient cw = CloudWatchClient.builder()
				.region(region)
				.build();
		// Define the metrics to send
		List<MetricDatum> metrics = new ArrayList<>();
		Dimension dimension = Dimension.builder()
				.name("DBServerName")
				.value(DebeziumPostgresMetricsConnector.getDatabaseServerName())
				.build();
		Dimension dimensionType = Dimension.builder()
				.name("Type")
				.value(dimensionTypeValue)
				.build();

		// Set an Instant object.
		String time = ZonedDateTime.now(ZoneOffset.UTC).format( DateTimeFormatter.ISO_INSTANT );
		Instant instant = Instant.parse(time); String[] metricsArr = new String[metricsSet.size()];


		try{
            LOGGER.info("Object Instance... {}", mbsc.getObjectInstance(connectorMBean));

			AttributeList jmxMetricList = mbsc.getAttributes(connectorMBean, (metricsSet.toArray(metricsArr)));

			for(Attribute attribute : jmxMetricList.asList()) {
                LOGGER.debug("{} {}", attribute.getName(), mbsc.getAttributes(connectorMBean, new String[]{attribute.getName()}));

				if (RegexPatternMatcher.isMatch(attribute.getName()) ){
					metrics.add(toMetricDatum(attribute.getName(),attribute.getName(),attribute.getValue(),instant,dimension,dimensionType));
				}
			}
			if (!metrics.isEmpty()){
				PutMetricDataRequest request = PutMetricDataRequest.builder()
						.namespace(DebeziumPostgresMetricsConnector.getCWNameSpace())
						.metricData(metrics).build();

				cw.putMetricData(request);
				LOGGER.info("Successfully pushed {} metrics to CloudWatch", dimensionTypeValue);
			}else {
				LOGGER.info("No CloudWatch metrics to push for  pushed {}", dimensionTypeValue);
			}


			}  catch (CloudWatchException e) {
			LOGGER.error("An error occurred while pushing the metrics to CW",e);
		}
			catch (Exception e) {
			throw new RuntimeException(e);
		}

		cw.close();
	}

	private MetricDatum toMetricDatum(String metricName, String metricDescription , Object metricValue,Instant instant,Dimension dimension ,Dimension dimensionType){

		StandardUnit unit = metricName.toLowerCase().contains("milli") ? StandardUnit.MILLISECONDS : StandardUnit.NONE ;
		Double dblMetricValue = metricValue != null?Double.parseDouble(String.valueOf(metricValue)):0D;
		return MetricDatum.builder()
				.metricName(metricDescription)
				.unit(unit)
				.value(dblMetricValue)
				.timestamp(instant)
				.dimensions(dimension,dimensionType).build();

	}

	private void extractJMXMetrics() {
		try {
			JMXServiceURL jmxUrl = new JMXServiceURL(String.format(JMX_URL_TEMPLATE, DebeziumPostgresMetricsConnector.getConnectJMXPort()));
			LOGGER.info("JMX URL : {}", jmxUrl);
			JMXConnector jmxConnector = JMXConnectorFactory.connect(jmxUrl, null);
			jmxConnector.connect();
			LOGGER.info("Connected to JMX Server Successfully");
			MBeanServerConnection mbsc = jmxConnector.getMBeanServerConnection();

			// Log the database server name
			String dbServerName = DebeziumPostgresMetricsConnector.getDatabaseServerName();
			LOGGER.info("Database Server Name: {}", dbServerName);

			// Update the object names based on the Debezium documentation
			String streamingObjName = String.format(STREAMING_MBEAN_OBJECT_NAME_TEMPLATE, dbServerName);
			ObjectName streamingMBean = new ObjectName(streamingObjName);
			pushCWMetric(mbsc, streamingMBean, "Streaming", DebeziumMetricSet.getStreamingMetrics());

			String snapshotObjName = String.format(SNAPSHOT_MBEAN_OBJECT_NAME_TEMPLATE, dbServerName);
			ObjectName snapshotMBean = new ObjectName(snapshotObjName);
			pushCWMetric(mbsc, snapshotMBean, "Snapshot", DebeziumMetricSet.getSnapshotMetrics());

			jmxConnector.close();

		} catch (IOException | JMException e) {
			LOGGER.error("An error occurred while retrieving JMXMetrics", e);
		}
	}
}
